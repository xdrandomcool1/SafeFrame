package com.childsafety.engine.sync

import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.NoCredentialException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleSignInErrorsTest {
    @Test
    fun `closing the picker stays silent`() {
        assertTrue(GoogleSignInErrors.closedByUser(GetCredentialCancellationException("activity is cancelled by the user.")))
        assertTrue(GoogleSignInErrors.closedByUser(GetCredentialCancellationException()))
    }

    @Test
    fun `a refused app is not a cancellation`() {
        val refused = GetCredentialCancellationException("[16] Account reauth failed.")
        assertFalse(GoogleSignInErrors.closedByUser(refused))
        assertEquals("[16] Account reauth failed.", GoogleSignInErrors.detail(refused))
        assertFalse(GoogleSignInErrors.closedByUser(NoCredentialException("cancelled by the user")))
    }

    @Test
    fun `detail falls back to the type and ignores other errors`() {
        assertTrue(GoogleSignInErrors.detail(GetCredentialUnknownException())!!.isNotBlank())
        assertNull(GoogleSignInErrors.detail(IllegalStateException("relay")))
    }
}
