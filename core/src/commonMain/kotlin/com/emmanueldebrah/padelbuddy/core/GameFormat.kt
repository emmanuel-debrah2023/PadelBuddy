package com.emmanueldebrah.padelbuddy.core

/** Singles or doubles. Nothing should assume four players (ADR-007). */
enum class GameFormat(val playersPerSide: Int) {
    SINGLES(1),
    DOUBLES(2),
}
