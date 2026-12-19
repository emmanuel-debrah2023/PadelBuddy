package com.emmanueldebrah.padelbuddy

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.emmanueldebrah.padelbuddy.sync.createPadelDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

fun createAppGraph(context: Context): AppGraph {
    val app = context.applicationContext
    return AppGraph(createPadelDriver(app), Dispatchers.IO, networkAvailable(app))
}

/** Whether the phone has a network, from the system's default-network callbacks. */
private fun networkAvailable(context: Context): Flow<Boolean> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(true)
        }

        override fun onLost(network: Network) {
            trySend(connectivity.activeNetwork != null)
        }
    }
    trySend(connectivity.activeNetwork != null)
    connectivity.registerDefaultNetworkCallback(callback)
    awaitClose { connectivity.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()
