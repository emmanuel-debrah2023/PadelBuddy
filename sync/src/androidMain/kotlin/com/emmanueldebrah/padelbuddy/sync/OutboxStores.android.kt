package com.emmanueldebrah.padelbuddy.sync

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase
import kotlinx.coroutines.Dispatchers

/** The outbox in the app's private database file. */
fun createOutboxStore(context: Context): OutboxStore =
    OutboxStore(AndroidSqliteDriver(PadelDatabase.Schema, context, DATABASE_NAME), Dispatchers.IO)
