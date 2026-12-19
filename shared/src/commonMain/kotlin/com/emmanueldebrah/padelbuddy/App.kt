package com.emmanueldebrah.padelbuddy

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.emmanueldebrah.padelbuddy.core.auth.AuthState
import com.emmanueldebrah.padelbuddy.feature.auth.SignInScreen
import com.emmanueldebrah.padelbuddy.feature.auth.SignInViewModel
import com.emmanueldebrah.padelbuddy.feature.social.GroupScreen
import com.emmanueldebrah.padelbuddy.feature.social.GroupViewModel
import com.emmanueldebrah.padelbuddy.feature.social.GroupsScreen
import com.emmanueldebrah.padelbuddy.feature.social.GroupsViewModel
import com.emmanueldebrah.padelbuddy.feature.social.LogMatchScreen
import com.emmanueldebrah.padelbuddy.feature.social.LogMatchViewModel
import com.emmanueldebrah.padelbuddy.feature.social.ScheduleSessionScreen
import com.emmanueldebrah.padelbuddy.feature.social.ScheduleSessionViewModel
import kotlinx.serialization.Serializable

@Serializable
private object GroupsRoute

@Serializable
private data class GroupRoute(val groupId: String)

@Serializable
private data class LogMatchRoute(val groupId: String)

@Serializable
private data class ScheduleRoute(val groupId: String)

@Composable
fun App(graph: AppGraph) {
    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            val authState by graph.auth.state.collectAsStateWithLifecycle(AuthState.Loading)
            when (val state = authState) {
                AuthState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                AuthState.SignedOut -> SignInScreen(viewModel { SignInViewModel(graph.auth) })
                is AuthState.SignedIn -> SignedInApp(graph, state.userId)
            }
        }
    }
}

@Composable
private fun SignedInApp(graph: AppGraph, me: String) {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = GroupsRoute) {
        composable<GroupsRoute> {
            GroupsScreen(
                viewModel = viewModel { GroupsViewModel(graph.social) },
                onOpenGroup = { nav.navigate(GroupRoute(it)) },
                onSignOut = graph::signOut,
            )
        }
        composable<GroupRoute> { entry ->
            val route = entry.toRoute<GroupRoute>()
            GroupScreen(
                viewModel = viewModel { GroupViewModel(graph.social, route.groupId, me) },
                onBack = { nav.popBackStack() },
                onLogMatch = { nav.navigate(LogMatchRoute(route.groupId)) },
                onSchedule = { nav.navigate(ScheduleRoute(route.groupId)) },
            )
        }
        composable<LogMatchRoute> { entry ->
            val route = entry.toRoute<LogMatchRoute>()
            LogMatchScreen(
                viewModel = viewModel { LogMatchViewModel(graph.social, route.groupId, me) },
                me = me,
                onDone = { nav.popBackStack() },
            )
        }
        composable<ScheduleRoute> { entry ->
            val route = entry.toRoute<ScheduleRoute>()
            ScheduleSessionScreen(
                viewModel = viewModel { ScheduleSessionViewModel(graph.social, route.groupId) },
                onDone = { nav.popBackStack() },
            )
        }
    }
}
