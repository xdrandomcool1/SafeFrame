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
 * Optional parent account: "Belépés Google-lel" so a new phone can restore the family.
 * The relay keeps a hash of the Google subject and the family key sealed under a 12-character
 * restore code that only the parent knows (core FamilyBackup). Off unless the build has a
 * Google Web client id (docs/RUNBOOK.md "Enable Google sign-in").
 */
object ParentAccount {
    val isConfigured: Boolean get() = BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    data class Status(val signedIn: Boolean = false, val backupAt: Long = 0L)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** A backup found after signing in on a new phone. */
    data class Backup(val familyId: String, val blob: String, val updatedAt: Long)

    fun load(context: Context) {
        val p = prefs(context)
        _status.value = Status(p.getBoolean("signed_in", false), p.getLong("backup_at", 0L))
    }

    /** Shows Google's account picker; returns the ID token. Throws if cancelled. */
    suspend fun googleIdToken(activity: Activity): String {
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

    /** Seals the family key under a new restore code and stores it; returns the code to show once. */
    suspend fun enableBackup(context: Context): String = withContext(Dispatchers.Default) {
        val api = requireNotNull(FamilySync.api) { "no relay" }
        val family = requireNotNull(FamilySync.family) { "not paired" }
        val code = FamilyBackup.newCode()
        val blob = FamilyBackup.seal(code, family) // ~1 s of PBKDF2, off the main thread
        withContext(Dispatchers.IO) { api.putBackup(family.familyId, blob, FamilyBackup.verifier(family.familyKey)) }
        prefs(context).edit().putLong("backup_at", System.currentTimeMillis()).apply()
        load(context)
        FamilyBackup.display(code)
    }

    suspend fun backups(): List<Backup> = withContext(Dispatchers.IO) {
        val api = requireNotNull(FamilySync.api) { "no relay" }
        val list = api.backups().optJSONArray("backups")
        (0 until (list?.length() ?: 0)).map {
            val o = list!!.getJSONObject(it)
            Backup(o.getString("familyId"), o.getString("blob"), o.optLong("updatedAt"))
        }
    }

    /**
     * Opens the backup with the code (throws FamilyBackup.WrongCode), proves it to the relay, which
     * then admits this phone to the family in place of the old one, and stores the family key.
     */
    suspend fun restore(context: Context, backup: Backup, code: String) {
        val secrets = withContext(Dispatchers.Default) { FamilyBackup.open(code, backup.familyId, backup.blob) }
        withContext(Dispatchers.IO) {
            requireNotNull(FamilySync.api).restore(backup.familyId, WireCrypto.b64u(FamilyBackup.proof(secrets.familyKey)))
        }
        FamilyStore.update { it.copy(role = DeviceRole.PARENT) }
        FamilySync.savePairing(secrets)
        prefs(context).edit().putLong("backup_at", backup.updatedAt).apply()
        load(context)
    }

    /** "Kilépés": the relay forgets the account and its backups. */
    suspend fun signOut(context: Context) {
        withContext(Dispatchers.IO) { runCatching { FamilySync.api?.deleteAccount() } }
        prefs(context).edit().clear().apply()
        load(context)
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("safeframe_account", Context.MODE_PRIVATE)
}
