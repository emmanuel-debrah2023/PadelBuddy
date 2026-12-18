package com.emmanueldebrah.padelbuddy.sync

import app.cash.sqldelight.driver.native.NativeSqliteDriver
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/** The outbox in the app's private database file. */
fun createOutboxStore(): OutboxStore =
    OutboxStore(NativeSqliteDriver(PadelDatabase.Schema, DATABASE_NAME), Dispatchers.IO)
