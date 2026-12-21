package com.childsafety.engine.sync

import android.app.Activity
import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.core.crypto.FamilyBackup
import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Parent-only Google sign-in (mandatory for the real parent app since 4.0.6) and optional
 * code-locked backup so a new phone can restore the family. The child role never uses this account.
 * The relay keeps a hash of the Google subject and the family key sealed under a 12-character
 * restore code that only the parent knows (core FamilyBackup). Sign-in requires a Google Web client
 * id (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Enable Google sign-in"); backup remains a separate choice.
 *
 * 2.18.0, several children: one backup per child's family, all under one code. The code-derived
 * key stays in this phone's secure store ([SEALING_KEY]), so a child added later is backed up
 * without asking for the code; a restore brings every child back.
 */
object ParentAccount {
    val isConfigured: Boolean get() = BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    /** [needsNewCode]: a child added later could not be backed up under the old code (2.17 backup). */
    data class Status(val signedIn: Boolean = false, val backupAt: Long = 0L, val needsNewCode: Boolean = false)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** A backup found after signing in on a new phone. */
    data class Backup(val familyId: String, val blob: String, val updatedAt: Long)

    fun load(context: Context) {
        val p = prefs(context)
        _status.value = Status(p.getBoolean("signed_in", false), p.getLong("backup_at", 0L), p.getBoolean("needs_new_code", false))
    }

    /** Shows Google's account picker; returns the ID token. Throws if cancelled. */
    suspend fun googleIdToken(activity: Activity): String {
        require(isConfigured) { "Google client id is not configured" }
        val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build()
        val result = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
        val credential = result.credential
        require(credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) { "not a Google credential" }
        return GoogleIdTokenCredential.createFrom(credential.data).idToken
    }

    /** Links this phone to the Google account; returns the families that have a backup. */
    suspend fun signIn(context: Context, idToken: String): List<String> = withContext(Dispatchers.IO) {
        val api = requireNotNull(FamilySync.api) { "no relay" }
        FamilySync.register()
        val res = api.signInWithGoogle(idToken)
        prefs(context).edit().putBoolean("signed_in", true).apply()
        load(context)
        val list = res.optJSONArray("backups")
        (0 until (list?.length() ?: 0)).map { list!!.getJSONObject(it).getString("familyId") }
    }

    /** Seals every child's family key under a new restore code; returns the code to show once. */
    suspend fun enableBackup(context: Context): String = withContext(Dispatchers.Default) {
        val api = requireNotNull(FamilySync.api) { "no relay" }
        val families = FamilySync.families
        require(families.isNotEmpty()) { "not paired" }
        val code = FamilyBackup.newCode()
        val key = FamilyBackup.sealingKey(code) // ~1 s of PBKDF2, off the main thread
        withContext(Dispatchers.IO) {
            for (f in families) api.putBackup(f.familyId, FamilyBackup.seal(key, f), FamilyBackup.verifier(f.familyKey))
        }
        SecureVault(context.applicationContext).put(SEALING_KEY, key.toJson().toString().toByteArray())
        prefs(context).edit().putLong("backup_at", System.currentTimeMillis()).apply()
        load(context)
        FamilyBackup.display(code)
    }

    /**
     * 2.18.0: a child added after the backup was switched on is backed up under the same code,
     * without asking for it. Best effort: without a kept key (a 2.17 backup) the parent is asked
     * to make a new code on the account screen ([needsNewCode]).
     */
    fun backupNewFamily(context: Context, family: com.childsafety.engine.core.sync.FamilySecrets) {
        if (!status.value.signedIn || status.value.backupAt == 0L) return
        Thread({
            val ok = runCatching {
                val key = SecureVault(context).get(SEALING_KEY)?.let { FamilyBackup.SealingKey.fromJson(org.json.JSONObject(String(it))) }
                    ?: error("no key kept")
                requireNotNull(FamilySync.api).putBackup(family.familyId, FamilyBackup.seal(key, family), FamilyBackup.verifier(family.familyKey))
            }.isSuccess
            prefs(context).edit().putBoolean("needs_new_code", !ok).apply()
            load(context)
        }, "SafeFrame-Backup").start()
    }

    /** The phone forgot its last child: the kept key goes too. */
    fun forgetSealingKey(context: Context) = SecureVault(context).remove(SEALING_KEY)

    suspend fun backups(): List<Backup> = withContext(Dispatchers.IO) {
        val api = requireNotNull(FamilySync.api) { "no relay" }
        val list = api.backups().optJSONArray("backups")
        (0 until (list?.length() ?: 0)).map {
            val o = list!!.getJSONObject(it)
            Backup(o.getString("familyId"), o.getString("blob"), o.optLong("updatedAt"))
        }
    }

    /**
     * Opens every backup the code opens (throws FamilyBackup.WrongCode when none does), proves each
     * to the relay, which then admits this phone to that family in place of the old phone, and
     * stores the family keys: the oldest backup becomes the first child. Returns how many children
     * came back; a family the relay refused (an older relay, or full) is skipped, unless none came back.
     */
    suspend fun restore(context: Context, backups: List<Backup>, code: String): Int {
        val opened = withContext(Dispatchers.Default) { FamilyBackup.openAll(code, backups.associate { it.familyId to it.blob }) }
        val order = backups.sortedBy { it.updatedAt }.map { it.familyId }
        var restored = 0
        var firstError: Throwable? = null
        for (o in opened.sortedBy { order.indexOf(it.secrets.familyId) }) {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(FamilySync.api).restore(o.secrets.familyId, WireCrypto.b64u(FamilyBackup.proof(o.secrets.familyKey)), addFamily = true)
                }
            }
            val err = ok.exceptionOrNull()
            if (err != null) {
                if (firstError == null) firstError = err
                continue
            }
            if (restored == 0) FamilyStore.update { it.copy(role = DeviceRole.PARENT) }
            ParentHousehold.addChild(context, o.secrets)
            restored++
        }
        if (restored == 0) throw firstError ?: FamilyBackup.WrongCode()
        SecureVault(context.applicationContext).put(SEALING_KEY, opened.first().key.toJson().toString().toByteArray())
        prefs(context).edit().putLong("backup_at", backups.maxOf { it.updatedAt }).putBoolean("needs_new_code", false).apply()
        load(context)
        return restored
    }

    /** "Kilépés": the relay forgets the account and its backups. */
    suspend fun signOut(context: Context) {
        withContext(Dispatchers.IO) { runCatching { FamilySync.api?.deleteAccount() } }
        forgetSealingKey(context.applicationContext)
        prefs(context).edit().clear().apply()
        load(context)
    }

    /** Secure-store name of the code-derived key ([FamilyBackup.SealingKey]). */
    const val SEALING_KEY = "backup_key"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("safeframe_account", Context.MODE_PRIVATE)
}
