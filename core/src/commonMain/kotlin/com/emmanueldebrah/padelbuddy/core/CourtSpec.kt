package com.emmanueldebrah.padelbuddy.core

/** Court size in metres. Independent of [GameFormat]: singles can be played on a doubles court. */
data class CourtSpec(val widthMetres: Double, val lengthMetres: Double) {
    companion object {
        val Doubles = CourtSpec(widthMetres = 10.0, lengthMetres = 20.0)
        val Singles = CourtSpec(widthMetres = 6.0, lengthMetres = 20.0)
    }
}
