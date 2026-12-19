package com.emmanueldebrah.padelbuddy.core.auth

import kotlinx.coroutines.flow.Flow

/** Signing in and out. Implemented by the backend module; screens depend only on this. */
interface AuthGateway {
    val state: Flow<AuthState>

    /** Emails a one-time sign-in code. Creates the account on first use. */
    suspend fun sendCode(email: String): AuthResult

    suspend fun verifyCode(email: String, code: String): AuthResult

    suspend fun signOut()
}

sealed interface AuthState {
    data object Loading : AuthState
    data object SignedOut : AuthState
    data class SignedIn(val userId: String, val email: String?) : AuthState
}

sealed interface AuthResult {
    data object Ok : AuthResult
    data class Failed(val message: String) : AuthResult
}
