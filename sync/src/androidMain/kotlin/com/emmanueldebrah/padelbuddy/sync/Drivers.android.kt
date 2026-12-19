package com.emmanueldebrah.padelbuddy.sync

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase

/** The app's private database file. */
fun createPadelDriver(context: Context): SqlDriver =
    AndroidSqliteDriver(PadelDatabase.Schema, context, DATABASE_NAME)
