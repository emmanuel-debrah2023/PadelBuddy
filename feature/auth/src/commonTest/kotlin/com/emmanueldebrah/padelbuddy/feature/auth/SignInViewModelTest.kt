package com.emmanueldebrah.padelbuddy.feature.auth

import com.emmanueldebrah.padelbuddy.core.auth.AuthGateway
import com.emmanueldebrah.padelbuddy.core.auth.AuthResult
import com.emmanueldebrah.padelbuddy.core.auth.AuthState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

class SignInViewModelTest {

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private class FakeAuth : AuthGateway {
        var sendResult: AuthResult = AuthResult.Ok
        var verifyResult: AuthResult = AuthResult.Ok
        val calls = mutableListOf<String>()
        override val state: Flow<AuthState> = flowOf(AuthState.SignedOut)
        override suspend fun sendCode(email: String): AuthResult = sendResult.also { calls += "send:$email" }
        override suspend fun verifyCode(email: String, code: String): AuthResult = verifyResult.also { calls += "verify:$email:$code" }
        override suspend fun signOut() {}
    }

    @Test
    fun sendingACodeMovesToTheCodeStep() = runTest {
        val auth = FakeAuth()
        val vm = SignInViewModel(auth)
        vm.onEmailChange("me@example.com")
        vm.sendCode()

        assertTrue(vm.state.value.codeSent)
        assertFalse(vm.state.value.busy)
        assertEquals(listOf("send:me@example.com"), auth.calls)
    }

    @Test
    fun aFailureStaysOnTheStepAndShowsWhy() = runTest {
        val auth = FakeAuth().apply { sendResult = AuthResult.Failed("Enter a valid email address.") }
        val vm = SignInViewModel(auth)
        vm.onEmailChange("nope")
        vm.sendCode()

        assertFalse(vm.state.value.codeSent)
        assertEquals("Enter a valid email address.", vm.state.value.error)
    }

    @Test
    fun theCodeFieldKeepsOnlyDigits() = runTest {
        val vm = SignInViewModel(FakeAuth())
        vm.onCodeChange("12 34-56")
        assertEquals("123456", vm.state.value.code)
    }

    @Test
    fun verifyingSendsTheEmailAndCode() = runTest {
        val auth = FakeAuth()
        val vm = SignInViewModel(auth)
        vm.onEmailChange("me@example.com")
        vm.sendCode()
        vm.onCodeChange("123456")
        vm.verify()

        assertEquals("verify:me@example.com:123456", auth.calls.last())
        assertNull(vm.state.value.error)
    }

    @Test
    fun usingADifferentEmailGoesBackButKeepsIt() = runTest {
        val vm = SignInViewModel(FakeAuth())
        vm.onEmailChange("me@example.com")
        vm.sendCode()
        vm.useDifferentEmail()

        assertFalse(vm.state.value.codeSent)
        assertEquals("me@example.com", vm.state.value.email)
    }
}
