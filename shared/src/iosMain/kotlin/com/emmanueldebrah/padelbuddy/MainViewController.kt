package com.emmanueldebrah.padelbuddy

import androidx.compose.ui.window.ComposeUIViewController
import com.emmanueldebrah.padelbuddy.sync.createPadelDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.flowOf

// iOS has no connectivity flow yet: uploads retry on their backoff (at most 5
// minutes) instead of starting the moment the network returns.
private val graph: AppGraph by lazy { AppGraph(createPadelDriver(), Dispatchers.IO, flowOf(true)) }

fun MainViewController() = ComposeUIViewController { App(graph) }
