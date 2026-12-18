package com.emmanueldebrah.padelbuddy.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase
import java.util.Properties
import kotlinx.coroutines.Dispatchers

/** The outbox in a SQLite file, for desktop tools and evaluation runs (ADR-006). */
fun createOutboxStore(databasePath: String): OutboxStore =
    OutboxStore(JdbcSqliteDriver("jdbc:sqlite:$databasePath", Properties(), PadelDatabase.Schema), Dispatchers.IO)
