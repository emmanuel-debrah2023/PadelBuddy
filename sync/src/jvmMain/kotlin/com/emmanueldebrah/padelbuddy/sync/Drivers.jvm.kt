package com.emmanueldebrah.padelbuddy.sync

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase
import java.util.Properties

/** A SQLite file, for desktop tools and evaluation runs (ADR-006). */
fun createPadelDriver(databasePath: String): SqlDriver =
    JdbcSqliteDriver("jdbc:sqlite:$databasePath", Properties(), PadelDatabase.Schema)
