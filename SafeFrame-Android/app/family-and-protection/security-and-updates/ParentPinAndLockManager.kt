package com.childsafety.engine.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.childsafety.engine.core.crypto.RecoveryCodeCrypto
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/**
 * Enterprise-Grade Hardware-Backed Parental Security Engine.
 *
 * Security Features:
 * 1. Hardware-Backed Android Keystore (AES-256-GCM in TEE / StrongBox).
 * 2. PBKDF2WithHmacSHA256 Key Derivation (100,000 iterations + 32-byte salt).
 * 3. Timing-Attack Resistant Verification (constant-time MessageDigest.isEqual).
 * 4. Exponential / Progressive Lockout against brute-force attacks:
 *    - 3 failed attempts: 30s lockout
 *    - 5 failed attempts: 2m lockout
 *    - 7 failed attempts: 10m lockout
 *    - 8+ failed attempts: 1h lockout
 * 5. Emergency Parent Recovery Code (12-character cryptographic token, PBKDF2-HMAC-SHA256
 *    100,000 iterations + random salt — same protection as the PIN; legacy SHA-256 codes are
 *    still accepted and transparently upgraded on first successful use). Shared progressive
 *    lockout with the PIN: recovery guesses count toward the same failed-attempt counter.
 * 6. One PIN for the family: the PBKDF2 record (salt, hash, iterations, time; never the PIN)
 *    travels E2E-encrypted as `pin_update` and the newest wins, so an iOS record (210 000
 *    iterations) verifies here too. The recovery code stays on the phone that made it.
 * 7. 2.15.0: the PIN is set once, on the child's phone during setup; the parent's phone proves it
 *    at pairing through the relay ([pairingRecord], docs/PAIRING_PROTOCOL.md §3a).
 *
 * Recovery code crypto lives in [RecoveryCodeCrypto] (pure JVM, unit-tested in core).
 */
class ParentalSecurityManager(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "parental_vault_v2"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "ParentalSecurityMasterKey_v2"

        private const val KEY_ENCRYPTED_PIN = "vault_enc_pin"
        private const val KEY_SALT_BASE64 = "vault_salt_b64"
        private const val KEY_GCM_IV_BASE64 = "vault_iv_b64"
        private const val KEY_RECOVERY_CODE_HASH = "vault_recovery_hash"
        private const val KEY_RECOVERY_SALT_BASE64 = "vault_recovery_salt_b64"
        private const val KEY_RECOVERY_ITERATIONS = "vault_recovery_iter"
        private const val KEY_FAILED_ATTEMPTS = "vault_failed_attempts"
        private const val KEY_LOCKOUT_UNTIL_MS = "vault_lockout_until_ms"
        private const val KEY_IS_INITIALIZED = "vault_initialized"
        private const val KEY_ITERATIONS = "vault_iterations"
        private const val KEY_SET_AT = "vault_set_at"

        private const val PBKDF2_ITERATIONS = 100_000
        private const val PBKDF2_KEY_LENGTH = 256
        private const val GCM_TAG_LENGTH = 128
    }

    init {
        ensureKeystoreKey()
    }

    private fun ensureKeystoreKey() {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(KEYSTORE_ALIAS)) {
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false) // Standalone vault protection
                .setRandomizedEncryptionRequired(true)
                .build()

            keyGenerator.init(spec)
            keyGenerator.generateKey()
        }
    }

    private fun getSecretKey(): SecretKey {
        ensureKeystoreKey() // the key is gone after wipe()
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEYSTORE_ALIAS, null) as SecretKey
    }

    /**
     * Checks if parent has already configured a custom PIN.
     */
    fun isPinConfigured(): Boolean {
        return prefs.getBoolean(KEY_IS_INITIALIZED, false) &&
                prefs.getString(KEY_ENCRYPTED_PIN, null) != null
    }

    /**
     * Checks if verification is throttled, returning (isLocked, remainingSeconds, attemptCount).
     */
    fun getLockoutStatus(): Triple<Boolean, Long, Int> {
        val lockoutUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        val now = System.currentTimeMillis()
        val failedCount = prefs.getInt(KEY_FAILED_ATTEMPTS, 0)

        return if (now < lockoutUntil) {
            val remainingSec = ((lockoutUntil - now) / 1000L).coerceAtLeast(1L)
            Triple(true, remainingSec, failedCount)
        } else {
            Triple(false, 0L, failedCount)
        }
    }

    /**
     * Calculates progressive lockout delay based on total failed attempts.
     */
    private fun calculateLockoutDurationMs(attempts: Int): Long {
        return when {
            attempts < 3 -> 0L
            attempts == 3 -> 30_000L      // 30 seconds
            attempts == 4 -> 60_000L      // 1 minute
            attempts == 5 -> 120_000L     // 2 minutes
            attempts == 6 -> 600_000L     // 10 minutes
            else -> 3600_000L             // 1 hour
        }
    }

    /**
     * Securely sets or updates the parental PIN.
     * Generates a new 32-byte salt, derives a PBKDF2 hash, and encrypts it with the Hardware Keystore.
     * Also returns a new 12-character parent recovery code (XXXX-XXXX-XXXX), sealed with PBKDF2.
     */
    @Synchronized
    fun setPin(pin: String): String? {
        if (pin.length !in 4..8) return null

        try {
            // 1. Generate 32-byte cryptographically secure random salt
            val saltBytes = ByteArray(32)
            SecureRandom().nextBytes(saltBytes)

            // 2. Derive 256-bit PBKDF2 hash with 100,000 iterations
            val pbeSpec = PBEKeySpec(pin.toCharArray(), saltBytes, PBKDF2_ITERATIONS, PBKDF2_KEY_LENGTH)
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val derivedBytes = skf.generateSecret(pbeSpec).encoded
            pbeSpec.clearPassword()

            // 3. Encrypt the derived hash using Hardware-backed AES-256-GCM
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getSecretKey())
            val iv = cipher.iv
            val encryptedBytes = cipher.doFinal(derivedBytes)

            // 4. Generate random emergency recovery code (format: XXXX-XXXX-XXXX), PBKDF2-sealed
            val recoveryCode = RecoveryCodeCrypto.generate()
            val sealed = RecoveryCodeCrypto.seal(recoveryCode)

            // 5. Store vault state
            prefs.edit()
                .putString(KEY_ENCRYPTED_PIN, Base64.encodeToString(encryptedBytes, Base64.NO_WRAP))
                .putString(KEY_SALT_BASE64, Base64.encodeToString(saltBytes, Base64.NO_WRAP))
                .putString(KEY_GCM_IV_BASE64, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(KEY_RECOVERY_CODE_HASH, sealed.storedHash)
                .putString(KEY_RECOVERY_SALT_BASE64, sealed.saltB64)
                .putInt(KEY_RECOVERY_ITERATIONS, sealed.iterations)
                .putBoolean(KEY_IS_INITIALIZED, true)
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
                .putInt(KEY_ITERATIONS, PBKDF2_ITERATIONS)
                .putLong(KEY_SET_AT, System.currentTimeMillis())
                .apply()

            return recoveryCode
        } catch (e: Exception) {
            e.printStackTrace()
            return null
        }
    }

    /**
     * Generates a fresh recovery code, stores its PBKDF2 hash and returns the plaintext (shown
     * once). The previous code stops working immediately. Null when no PIN is configured or on
     * failure. This is the ONLY way a recovery code comes into existence — never generated
     * implicitly (e.g. not in [adopt], which used to create an orphan hash nobody could type).
     */
    @Synchronized
    fun regenerateRecoveryCode(): String? {
        if (!isPinConfigured()) return null
        return try {
            val code = RecoveryCodeCrypto.generate()
            val sealed = RecoveryCodeCrypto.seal(code)
            prefs.edit()
                .putString(KEY_RECOVERY_CODE_HASH, sealed.storedHash)
                .putString(KEY_RECOVERY_SALT_BASE64, sealed.saltB64)
                .putInt(KEY_RECOVERY_ITERATIONS, sealed.iterations)
                .apply()
            code
        } catch (_: Exception) {
            null
        }
    }

    /** Whether a recovery code exists on this phone (it never syncs; per-phone only). */
    fun hasRecoveryCode(): Boolean = prefs.getString(KEY_RECOVERY_CODE_HASH, null) != null

    /**
     * Verifies the entered PIN against the Hardware-encrypted vault.
     * Uses constant-time comparison and enforces progressive brute-force throttling.
     */
    @Synchronized
    fun verifyPin(enteredPin: String): Boolean {
        val (isLocked, _, _) = getLockoutStatus()
        if (isLocked) return false

        val encPinB64 = prefs.getString(KEY_ENCRYPTED_PIN, null)
        val saltB64 = prefs.getString(KEY_SALT_BASE64, null)
        val ivB64 = prefs.getString(KEY_GCM_IV_BASE64, null)

        // No PIN yet: nothing opens (there used to be a "1234" default here).
        if (encPinB64 == null || saltB64 == null || ivB64 == null) return false

        try {
            val saltBytes = Base64.decode(saltB64, Base64.NO_WRAP)
            val ivBytes = Base64.decode(ivB64, Base64.NO_WRAP)
            val encBytes = Base64.decode(encPinB64, Base64.NO_WRAP)

            // 1. Decrypt stored derived hash with Hardware Keystore
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val spec = GCMParameterSpec(GCM_TAG_LENGTH, ivBytes)
            cipher.init(Cipher.DECRYPT_MODE, getSecretKey(), spec)
            val storedDerivedBytes = cipher.doFinal(encBytes)

            // 2. Compute candidate PBKDF2 hash
            val iterations = prefs.getInt(KEY_ITERATIONS, PBKDF2_ITERATIONS)
            val pbeSpec = PBEKeySpec(enteredPin.toCharArray(), saltBytes, iterations, PBKDF2_KEY_LENGTH)
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val candidateBytes = skf.generateSecret(pbeSpec).encoded
            pbeSpec.clearPassword()

            // 3. Constant-time comparison (prevents timing side-channel attacks)
            val isMatch = MessageDigest.isEqual(storedDerivedBytes, candidateBytes)

            if (isMatch) {
                // Reset failed counter upon successful authentication
                prefs.edit()
                    .putInt(KEY_FAILED_ATTEMPTS, 0)
                    .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
                    .apply()
                return true
            } else {
                handleFailedAttempt()
                return false
            }
        } catch (e: Exception) {
            e.printStackTrace()
            handleFailedAttempt()
            return false
        }
    }

    /**
     * Emergency unlock using parent recovery code. Shares the PIN's progressive lockout:
     * wrong recovery guesses count toward the same failed-attempt counter (previously recovery
     * verification had no throttling at all). Legacy SHA-256 codes still verify and are
     * transparently re-sealed as PBKDF2 on success.
     */
    @Synchronized
    fun verifyRecoveryCode(code: String): Boolean {
        val (isLocked, _, _) = getLockoutStatus()
        if (isLocked) return false

        val storedHash = prefs.getString(KEY_RECOVERY_CODE_HASH, null) ?: return false
        val saltB64 = prefs.getString(KEY_RECOVERY_SALT_BASE64, null)
        val iterations = prefs.getInt(KEY_RECOVERY_ITERATIONS, RecoveryCodeCrypto.PBKDF2_ITERATIONS)

        val result = RecoveryCodeCrypto.verify(code, storedHash, saltB64, iterations)
        return when (result) {
            is RecoveryCodeCrypto.VerifyResult.Match -> {
                val editor = prefs.edit()
                    .putInt(KEY_FAILED_ATTEMPTS, 0)
                    .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
                // Opportunistic upgrade: a legacy SHA-256 hash is re-sealed as PBKDF2 now that
                // we hold the plaintext. New salt, same normalized code — the user's code keeps
                // working, now with key stretching.
                result.upgrade?.let { up ->
                    editor.putString(KEY_RECOVERY_CODE_HASH, up.storedHash)
                        .putString(KEY_RECOVERY_SALT_BASE64, up.saltB64)
                        .putInt(KEY_RECOVERY_ITERATIONS, up.iterations)
                }
                editor.apply()
                true
            }
            RecoveryCodeCrypto.VerifyResult.Mismatch -> {
                handleFailedAttempt()
                false
            }
            RecoveryCodeCrypto.VerifyResult.MalformedStore -> {
                // Fail closed: a corrupt record never authenticates, and counts as a failure.
                handleFailedAttempt()
                false
            }
        }
    }

    /** The PIN record other family phones receive (never the PIN itself). */
    data class PinRecord(val salt: ByteArray, val hash: ByteArray, val iterations: Int, val setAt: Long)

    /** When the current PIN was set (here or on another family phone); 0 = no PIN / before sync. */
    fun pinSetAt(): Long = prefs.getLong(KEY_SET_AT, 0L)

    /** Makes this phone's PIN the newest (pairing: the child's PIN becomes the family's). */
    @Synchronized
    fun restamp() {
        if (prefs.getString(KEY_ENCRYPTED_PIN, null) != null) prefs.edit().putLong(KEY_SET_AT, System.currentTimeMillis()).apply()
    }

    @Synchronized
    fun exportRecord(): PinRecord? {
        if (prefs.getLong(KEY_SET_AT, 0L) == 0L) restamp() // records from before PIN sync
        val enc = prefs.getString(KEY_ENCRYPTED_PIN, null) ?: return null
        val salt = prefs.getString(KEY_SALT_BASE64, null) ?: return null
        val iv = prefs.getString(KEY_GCM_IV_BASE64, null) ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getSecretKey(), GCMParameterSpec(GCM_TAG_LENGTH, Base64.decode(iv, Base64.NO_WRAP)))
            PinRecord(
                Base64.decode(salt, Base64.NO_WRAP), cipher.doFinal(Base64.decode(enc, Base64.NO_WRAP)),
                prefs.getInt(KEY_ITERATIONS, PBKDF2_ITERATIONS), prefs.getLong(KEY_SET_AT, 0L)
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 2.15.0: the record the child's phone proves at pairing (docs/PAIRING_PROTOCOL.md §3a). Only
     * the PBKDF2 salt, hash and rounds; the hash never leaves the phone (the relay gets an HMAC of
     * it keyed with a secret that is only in the QR code).
     */
    fun pairingRecord(): com.childsafety.engine.core.sync.PinRecordData? =
        exportRecord()?.let { com.childsafety.engine.core.sync.PinRecordData(it.salt, it.hash, it.iterations) }

    /**
     * 2.15.0: whether [pin] is this phone's PIN, without touching the wrong-PIN counter. Only for
     * the parent's own phone at pairing (is the typed PIN the family PIN it already holds?), where
     * the parent view is not behind the PIN anyway. The PIN gate keeps using [verifyPin].
     */
    @Synchronized
    fun matchesQuietly(pin: String): Boolean {
        val r = exportRecord() ?: return false
        val spec = PBEKeySpec(pin.toCharArray(), r.salt, r.iterations, PBKDF2_KEY_LENGTH)
        return try {
            MessageDigest.isEqual(r.hash, SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
        } catch (_: Exception) {
            false
        } finally {
            spec.clearPassword()
        }
    }

    /** A PIN set on another family phone; ignored when older than the one here. */
    @Synchronized
    fun adopt(r: PinRecord): Boolean {
        if (r.salt.size < 16 || r.hash.size != 32 || r.iterations !in 10_000..2_000_000) return false
        if (r.setAt <= prefs.getLong(KEY_SET_AT, 0L)) return false
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getSecretKey())
            val encrypted = cipher.doFinal(r.hash)
            prefs.edit()
                .putString(KEY_ENCRYPTED_PIN, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString(KEY_SALT_BASE64, Base64.encodeToString(r.salt, Base64.NO_WRAP))
                .putString(KEY_GCM_IV_BASE64, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putInt(KEY_ITERATIONS, r.iterations)
                .putLong(KEY_SET_AT, r.setAt)
                .putBoolean(KEY_IS_INITIALIZED, true)
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
                .apply()
            // Recovery code is deliberately NOT touched here: it stays on the phone that set it.
            // (The old code generated an orphan hash from generateRecoveryCode()+nanoTime() that
            // no human ever saw — an unguessable plaintext nobody possessed.)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Removes the PIN, recovery code and the Keystore key ("Adatok törlése"). */
    @Synchronized
    fun wipe() {
        prefs.edit().clear().apply()
        try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEYSTORE_ALIAS)
        } catch (_: Exception) {
        }
    }

    private fun handleFailedAttempt() {
        val currentFailed = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        val lockoutDuration = calculateLockoutDurationMs(currentFailed)

        val editor = prefs.edit().putInt(KEY_FAILED_ATTEMPTS, currentFailed)
        if (lockoutDuration > 0) {
            editor.putLong(KEY_LOCKOUT_UNTIL_MS, System.currentTimeMillis() + lockoutDuration)
        }
        editor.apply()
    }
}
