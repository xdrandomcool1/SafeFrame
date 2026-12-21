package com.childsafety.engine.sync

import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException

/**
 * 4.1.1: Google reports a wrong OAuth setup (package name + SHA-1 not registered) after the account
 * was chosen, and as a *cancellation* ("[16] Account reauth failed."). Treating every cancellation
 * as "the parent closed the picker" hid that completely, so only a real close stays silent.
 */
object GoogleSignInErrors {
    private const val MAX = 140

    /** The parent closed the picker: nothing to say. */
    fun closedByUser(e: Throwable): Boolean {
        if (e !is GetCredentialCancellationException) return false
        val message = e.errorMessage?.toString().orEmpty()
        return message.isBlank() || USER_CLOSED.containsMatchIn(message)
    }

    /** Google's own code and text for the error card; null for errors that are not Google's. */
    fun detail(e: Throwable): String? {
        if (e !is GetCredentialException) return null
        val message = e.errorMessage?.toString()?.trim().orEmpty()
        return message.ifEmpty { e.type.substringAfterLast('.') }.take(MAX)
    }

    private val USER_CLOSED = Regex("cancell?ed by (the )?user", RegexOption.IGNORE_CASE)
}
