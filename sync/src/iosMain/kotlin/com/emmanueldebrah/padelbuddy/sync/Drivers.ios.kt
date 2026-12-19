package com.emmanueldebrah.padelbuddy.sync

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase

/** The app's private database file. */
fun createPadelDriver(): SqlDriver = NativeSqliteDriver(PadelDatabase.Schema, DATABASE_NAME)
