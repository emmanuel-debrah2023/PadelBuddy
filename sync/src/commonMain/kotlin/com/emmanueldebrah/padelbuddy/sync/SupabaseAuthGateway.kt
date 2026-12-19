package com.emmanueldebrah.padelbuddy.sync

import com.emmanueldebrah.padelbuddy.core.auth.AuthGateway
import com.emmanueldebrah.padelbuddy.core.auth.AuthResult
import com.emmanueldebrah.padelbuddy.core.auth.AuthState
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.OTP
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.exceptions.RestException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.io.IOException

/**
 * Email one-time-code sign-in through Supabase Auth. Apple and Google sign-in
 * join this once their accounts exist (PAD-17).
 */
class SupabaseAuthGateway(private val client: SupabaseClient) : AuthGateway {

    override val state: Flow<AuthState> = client.auth.sessionStatus.map { status ->
        when (status) {
            is SessionStatus.Authenticated -> status.session.user
                ?.let { AuthState.SignedIn(it.id, it.email) }
                ?: AuthState.Loading
            // Offline at start-up: keep the saved session so the app works offline.
            is SessionStatus.RefreshFailure -> client.auth.currentUserOrNull()
                ?.let { AuthState.SignedIn(it.id, it.email) }
                ?: AuthState.SignedOut
            is SessionStatus.NotAuthenticated -> AuthState.SignedOut
            SessionStatus.Initializing -> AuthState.Loading
        }
    }.distinctUntilChanged()

    override suspend fun sendCode(email: String): AuthResult {
        val address = email.trim()
        if (!address.matches(EMAIL)) return AuthResult.Failed("Enter a valid email address.")
        return attempt {
            client.auth.signInWith(OTP) {
                this.email = address
                createUser = true
            }
        }
    }

    override suspend fun verifyCode(email: String, code: String): AuthResult {
        val digits = code.filter { it.isDigit() }
        if (digits.length < 6) return AuthResult.Failed("Enter the code from the email.")
        return attempt { client.auth.verifyEmailOtp(OtpType.Email.EMAIL, email.trim(), digits) }
    }

    override suspend fun signOut() {
        try {
            client.auth.signOut()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline: forget the session on this phone anyway.
            client.auth.clearSession()
        }
    }

    private suspend fun attempt(block: suspend () -> Unit): AuthResult = try {
        block()
        AuthResult.Ok
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        AuthResult.Failed("You're offline. Connect to the internet and try again.")
    } catch (e: RestException) {
        AuthResult.Failed(friendlyAuthError(e.error, e.statusCode))
    }

    private companion object {
        val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    }
}

internal fun friendlyAuthError(code: String, status: Int): String = when {
    code == "otp_expired" || code == "otp_disabled" || status == 403 ->
        "That code is wrong or has expired. Ask for a new one."
    code.startsWith("over_") || status == 429 ->
        "Too many attempts. Wait a few minutes and try again."
    code == "email_address_invalid" || code == "validation_failed" ->
        "That email address can't be used."
    code == "signup_disabled" -> "New sign-ups are switched off."
    else -> "Sign-in failed. Try again in a moment."
}
