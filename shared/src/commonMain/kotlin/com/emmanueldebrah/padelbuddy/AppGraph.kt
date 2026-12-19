package com.emmanueldebrah.padelbuddy

import app.cash.sqldelight.db.SqlDriver
import com.emmanueldebrah.padelbuddy.core.auth.AuthGateway
import com.emmanueldebrah.padelbuddy.core.auth.AuthState
import com.emmanueldebrah.padelbuddy.social.SocialRepository
import com.emmanueldebrah.padelbuddy.sync.LocalSocialRepository
import com.emmanueldebrah.padelbuddy.sync.OutboxStore
import com.emmanueldebrah.padelbuddy.sync.SupabaseAuthGateway
import com.emmanueldebrah.padelbuddy.sync.SupabaseSocialRemote
import com.emmanueldebrah.padelbuddy.sync.SupabaseUploader
import com.emmanueldebrah.padelbuddy.sync.SyncEngine
import com.emmanueldebrah.padelbuddy.sync.createPadelSupabaseClient
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Builds the app's objects once per process and keeps the background work
 * running: uploads drain while the user is signed in and online, and signing
 * out wipes local data so the next person on the phone starts clean.
 */
class AppGraph(driver: SqlDriver, ioContext: CoroutineContext, online: Flow<Boolean>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val supabase = createPadelSupabaseClient(AppConfig.SUPABASE_URL, AppConfig.SUPABASE_PUBLISHABLE_KEY)
    private val database = PadelDatabase(driver)
    private val outbox = OutboxStore(database, ioContext)
    private val engine = SyncEngine(outbox, SupabaseUploader(supabase))
    private val userId = MutableStateFlow<String?>(null)
    private val repository = LocalSocialRepository(
        database = database,
        outbox = outbox,
        engine = engine,
        remote = SupabaseSocialRemote(supabase),
        userId = userId,
        ioContext = ioContext,
    )

    val auth: AuthGateway = SupabaseAuthGateway(supabase)
    val social: SocialRepository get() = repository

    init {
        scope.launch {
            auth.state.collect { state ->
                when (state) {
                    is AuthState.SignedIn -> if (userId.value != state.userId) {
                        userId.value = state.userId
                        repository.refresh()
                    }
                    AuthState.SignedOut -> {
                        userId.value = null
                        repository.clearLocalData()
                    }
                    AuthState.Loading -> Unit
                }
            }
        }
        scope.launch {
            userId.map { it != null }.distinctUntilChanged().collectLatest { signedIn ->
                if (signedIn) engine.runWhenOnline(online)
            }
        }
    }

    fun signOut() {
        scope.launch { auth.signOut() }
    }
}
