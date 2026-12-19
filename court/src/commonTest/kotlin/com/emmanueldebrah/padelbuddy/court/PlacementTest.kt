package com.emmanueldebrah.padelbuddy.court

import com.emmanueldebrah.padelbuddy.core.CourtSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LensTest {
    @Test
    fun fieldsOfViewMatchPhoneLenses() {
        // 26 mm equivalent: about 67° across; 13 mm: about 106°.
        assertClose(67.3, Lens.MAIN.horizontalFovDeg, 0.5)
        assertClose(106.2, Lens.ULTRAWIDE.horizontalFovDeg, 0.5)
        assertTrue(Lens.MAIN.verticalFovDeg < Lens.MAIN.horizontalFovDeg)
    }
}

class PinholeCameraTest {
    private val camera = PinholeCamera(Vec3(5.0, -1.0, 2.0), pitchRad = 0.0, lens = Lens.MAIN, widthPx = 1920, heightPx = 1080)

    @Test
    fun aPointOnTheAxisLandsInTheCentre() {
        val p = camera.project(Vec3(5.0, 9.0, 2.0))
        assertNotNull(p)
        assertClose(960.0, p.x, 1e-6)
        assertClose(540.0, p.y, 1e-6)
    }

    @Test
    fun aPointAtHalfTheFieldOfViewLandsOnTheEdge() {
        val distance = 10.0
        val p = camera.project(Vec3(5.0 + distance * Lens.MAIN.tanHalfH, -1.0 + distance, 2.0))
        assertNotNull(p)
        assertClose(1920.0, p.x, 1e-6)
    }

    @Test
    fun pointsBehindTheCameraAreNotProjected() {
        assertNull(camera.project(Vec3(5.0, -2.0, 2.0)))
    }

    @Test
    fun tiltingDownMovesTheFloorUpTheImage() {
        val floor = Vec3(5.0, 5.0, 0.0)
        val level = camera.project(floor)!!
        val tilted = PinholeCamera(camera.position, radians(15.0), Lens.MAIN, 1920, 1080).project(floor)!!
        assertTrue(tilted.y < level.y)
    }
}

class PlacementCalculatorTest {
    private val tripod = Mount("tripod", 1.5, 0.5)
    private val mesh = Mount("mesh", 3.5, 0.1)

    @Test
    fun theUltrawideSeesAtLeastAsMuchAsTheMainLens() {
        for (mount in listOf(tripod, mesh)) {
            val main = PlacementCalculator.analyse(mount, Lens.MAIN, CourtSpec.Doubles)
            val wide = PlacementCalculator.analyse(mount, Lens.ULTRAWIDE, CourtSpec.Doubles)
            assertTrue(wide.floorVisible >= main.floorVisible - 0.01, "${mount.name}: ${wide.floorVisible} vs ${main.floorVisible}")
        }
    }

    @Test
    fun theNarrowerSinglesCourtIsNeverHarderToSee() {
        for (mount in listOf(tripod, mesh)) for (lens in listOf(Lens.MAIN, Lens.ULTRAWIDE)) {
            val doubles = PlacementCalculator.analyse(mount, lens, CourtSpec.Doubles)
            val singles = PlacementCalculator.analyse(mount, lens, CourtSpec.Singles)
            assertTrue(singles.floorVisible >= doubles.floorVisible - 0.01)
        }
    }

    @Test
    fun aTripodJustBehindTheGlassMissesTheNearCornersWithTheMainLens() {
        val r = PlacementCalculator.analyse(tripod, Lens.MAIN, CourtSpec.Doubles)
        assertFalse(r.nearCornersVisible)
    }

    @Test
    fun theMainLensNeedsAboutSevenMetresOfSetbackAtTripodHeight() {
        // ADR-002 estimated about 7 m; half the 10 m width over tan(33.7°) is 7.5 m.
        val s = PlacementCalculator.minimumSetbackForCorners(1.5, Lens.MAIN, CourtSpec.Doubles)
        assertNotNull(s)
        assertTrue(s in 6.5..9.0, "got $s m")
    }

    @Test
    fun theFarEndIsResolvedMoreCoarselyThanTheNearEnd() {
        val far = Mount("far back", 2.5, 8.0)
        val r = PlacementCalculator.analyse(far, Lens.MAIN, CourtSpec.Doubles)
        val near = r.depthCmPerPx.first()
        val farEnd = r.depthCmPerPx.last()
        assertNotNull(near)
        assertNotNull(farEnd)
        assertTrue(farEnd > near)
    }

    @Test
    fun aCourtCropNeverMakesTheBallSmaller() {
        for (lens in listOf(Lens.MAIN, Lens.ULTRAWIDE)) {
            val r = PlacementCalculator.analyse(mesh, lens, CourtSpec.Doubles)
            assertTrue(r.ballPxFarCourtCrop >= r.ballPxFarModel - 1e-9)
            assertTrue(r.ballPxFarCourtCrop <= r.ballPxFarCapture + 1e-9)
        }
    }

    @Test
    fun theBallIsSmallerThroughTheWiderLens() {
        val main = PlacementCalculator.analyse(mesh, Lens.MAIN, CourtSpec.Doubles)
        val wide = PlacementCalculator.analyse(mesh, Lens.ULTRAWIDE, CourtSpec.Doubles)
        assertTrue(wide.ballPxFarCapture < main.ballPxFarCapture)
    }
}

private fun assertClose(expected: Double, actual: Double, tolerance: Double) {
    assertTrue(abs(expected - actual) <= tolerance, "expected $expected ± $tolerance, got $actual")
}
