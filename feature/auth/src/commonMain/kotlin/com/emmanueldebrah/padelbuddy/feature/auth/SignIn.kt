package com.emmanueldebrah.padelbuddy.feature.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.emmanueldebrah.padelbuddy.core.auth.AuthGateway
import com.emmanueldebrah.padelbuddy.core.auth.AuthResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SignInState(
    val email: String = "",
    val code: String = "",
    val codeSent: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
)

/** Email one-time-code sign-in. Signing in moves the app on by itself through [AuthGateway.state]. */
class SignInViewModel(private val auth: AuthGateway) : ViewModel() {
    private val _state = MutableStateFlow(SignInState())
    val state: StateFlow<SignInState> = _state.asStateFlow()

    fun onEmailChange(email: String) = _state.update { it.copy(email = email, error = null) }

    fun onCodeChange(code: String) = _state.update { it.copy(code = code.filter(Char::isDigit).take(10), error = null) }

    fun sendCode() = attempt(onOk = { it.copy(codeSent = true, code = "") }) { auth.sendCode(state.value.email) }

    fun verify() = attempt { auth.verifyCode(state.value.email, state.value.code) }

    fun useDifferentEmail() = _state.update { SignInState(email = it.email) }

    private fun attempt(
        onOk: (SignInState) -> SignInState = { it },
        action: suspend () -> AuthResult,
    ) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val result = action()
            _state.update {
                when (result) {
                    AuthResult.Ok -> onOk(it.copy(busy = false))
                    is AuthResult.Failed -> it.copy(busy = false, error = result.message)
                }
            }
        }
    }
}

@Composable
fun SignInScreen(viewModel: SignInViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SignInContent(
        state = state,
        onEmailChange = viewModel::onEmailChange,
        onCodeChange = viewModel::onCodeChange,
        onSendCode = { viewModel.sendCode() },
        onVerify = { viewModel.verify() },
        onUseDifferentEmail = viewModel::useDifferentEmail,
    )
}

@Composable
fun SignInContent(
    state: SignInState,
    onEmailChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onSendCode: () -> Unit,
    onVerify: () -> Unit,
    onUseDifferentEmail: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().safeContentPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text("PadelBuddy", style = MaterialTheme.typography.headlineMedium)
        Text(
            if (state.codeSent) "We emailed a code to ${state.email.trim()}." else "Sign in with your email. We'll send you a code.",
            style = MaterialTheme.typography.bodyMedium,
        )
        val fieldModifier = Modifier.fillMaxWidth().widthIn(max = 420.dp)
        if (!state.codeSent) {
            OutlinedTextField(
                value = state.email,
                onValueChange = onEmailChange,
                label = { Text("Email") },
                singleLine = true,
                enabled = !state.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Send),
                modifier = fieldModifier,
            )
            Button(onClick = onSendCode, enabled = !state.busy && state.email.isNotBlank()) {
                Text("Send code")
            }
        } else {
            OutlinedTextField(
                value = state.code,
                onValueChange = onCodeChange,
                label = { Text("Code") },
                singleLine = true,
                enabled = !state.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                modifier = fieldModifier,
            )
            Button(onClick = onVerify, enabled = !state.busy && state.code.length >= 6) {
                Text("Sign in")
            }
            TextButton(onClick = onUseDifferentEmail, enabled = !state.busy) { Text("Use a different email") }
        }
        if (state.busy) CircularProgressIndicator()
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
