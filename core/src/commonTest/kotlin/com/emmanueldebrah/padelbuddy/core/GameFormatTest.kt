package com.emmanueldebrah.padelbuddy.core

import kotlin.test.Test
import kotlin.test.assertEquals

class GameFormatTest {
    @Test
    fun singlesAndDoublesHaveTheRightPlayerCounts() {
        assertEquals(1, GameFormat.SINGLES.playersPerSide)
        assertEquals(2, GameFormat.DOUBLES.playersPerSide)
    }
}
