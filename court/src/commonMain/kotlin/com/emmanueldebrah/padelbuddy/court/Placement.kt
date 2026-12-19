package com.emmanueldebrah.padelbuddy.court

import com.emmanueldebrah.padelbuddy.core.CourtSpec
import kotlin.math.max
import kotlin.math.min

/** Where the phone is: centred across the court, [setbackM] behind the near back wall, [heightM] up. */
data class Mount(val name: String, val heightM: Double, val setbackM: Double)

/** Video and model resolutions the numbers are reported at. */
data class Resolution(
    val captureWidthPx: Int = 1920,
    val captureHeightPx: Int = 1080,
    val modelWidthPx: Int = 640,
) {
    val modelScale: Double get() = modelWidthPx.toDouble() / captureWidthPx
}

/** What one mount and lens can see of one court format. Resolutions are at the model input unless noted. */
data class PlacementReport(
    val mount: Mount,
    val lens: Lens,
    val court: CourtSpec,
    val pitchDeg: Double,
    /** Share of the court floor inside the frame, 0..1. */
    val floorVisible: Double,
    val nearCornersVisible: Boolean,
    val farCornersVisible: Boolean,
    /** Centimetres of court depth per pixel along the centre line, near baseline / net / far baseline. Null if not visible. */
    val depthCmPerPx: List<Double?>,
    /** Centimetres across the court per pixel at the far baseline. */
    val lateralCmPerPxFar: Double?,
    /** Ball diameter in pixels at the far baseline, 1 m up, in full capture resolution. */
    val ballPxFarCapture: Double,
    /** The same ball after scaling the whole frame to the model input. */
    val ballPxFarModel: Double,
    /**
     * The same ball when only the far quarter of the court (15 to 20 m) is cropped
     * out of the capture and fed to the model, scaled down only if that crop is
     * wider than the model input. A best case for a court-aware crop at the far end.
     */
    val ballPxFarEndCrop: Double,
)

/**
 * Works out, for each camera placement, how much of the court is visible and
 * how finely it is resolved (PAD-2, ADR-002).
 */
object PlacementCalculator {
    const val COURT_WIDTH_M = 10.0
    const val COURT_LENGTH_M = 20.0
    const val BALL_DIAMETER_M = 0.065
    private const val GRID_M = 0.1
    private const val SEARCH_GRID_M = 0.25

    /** Depths along the court where depth resolution is reported: near baseline, net, far baseline. */
    val DEPTH_SAMPLES_M = listOf(0.5, 10.0, 19.5)

    /** Analyses [mount] with [lens] on [court], tilting the camera to show the most court floor. */
    fun analyse(mount: Mount, lens: Lens, court: CourtSpec, resolution: Resolution = Resolution()): PlacementReport {
        val pitch = bestPitchDeg(mount, lens, court, resolution)
        return report(mount, lens, court, resolution, pitch)
    }

    fun camera(mount: Mount, lens: Lens, pitchDeg: Double, resolution: Resolution) = PinholeCamera(
        position = Vec3(COURT_WIDTH_M / 2, -mount.setbackM, mount.heightM),
        pitchRad = radians(pitchDeg),
        lens = lens,
        widthPx = resolution.captureWidthPx,
        heightPx = resolution.captureHeightPx,
    )

    /** Share of the court floor the camera sees, sampled on a [grid]-metre grid. */
    fun floorVisible(camera: PinholeCamera, court: CourtSpec, grid: Double = GRID_M): Double {
        val left = (COURT_WIDTH_M - court.widthMetres) / 2
        val cols = (court.widthMetres / grid).toInt()
        val rows = (court.lengthMetres / grid).toInt()
        var seen = 0
        for (i in 0 until cols) {
            val x = left + (i + 0.5) * grid
            for (j in 0 until rows) {
                if (camera.sees(Vec3(x, (j + 0.5) * grid, 0.0))) seen++
            }
        }
        return seen.toDouble() / (cols * rows)
    }

    /**
     * The downward tilt, in 0.5° steps, that shows the most floor. When a range
     * of tilts all tie (often everything is visible), the middle of the range
     * is taken, leaving equal margin at the near and far ends.
     */
    fun bestPitchDeg(mount: Mount, lens: Lens, court: CourtSpec, resolution: Resolution = Resolution()): Double {
        val candidates = (-20..180).map { it * 0.5 }
        val scores = candidates.map { floorVisible(camera(mount, lens, it, resolution), court, SEARCH_GRID_M) }
        val best = scores.max()
        val tied = candidates.filterIndexed { i, _ -> scores[i] >= best - 1e-9 }
        return tied[tied.size / 2]
    }

    /** The smallest setback, in 10 cm steps up to [maxM], at which all four court corners are in frame. */
    fun minimumSetbackForCorners(heightM: Double, lens: Lens, court: CourtSpec, maxM: Double = 20.0): Double? {
        var s = 0.0
        while (s <= maxM + 1e-9) {
            val r = analyse(Mount("search", heightM, s), lens, court)
            if (r.nearCornersVisible && r.farCornersVisible) return s
            s += 0.1
        }
        return null
    }

    private fun report(mount: Mount, lens: Lens, court: CourtSpec, resolution: Resolution, pitchDeg: Double): PlacementReport {
        val cam = camera(mount, lens, pitchDeg, resolution)
        val left = (COURT_WIDTH_M - court.widthMetres) / 2
        val right = left + court.widthMetres
        val centre = COURT_WIDTH_M / 2
        val scale = resolution.modelScale

        fun cmPerPx(a: Vec3, b: Vec3): Double? {
            val pa = cam.project(a)
            val pb = cam.project(b)
            if (!cam.inFrame(pa) || !cam.inFrame(pb)) return null
            val dist = kotlin.math.hypot(pa!!.x - pb!!.x, pa.y - pb.y) * scale
            val metres = kotlin.math.sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y) + (a.z - b.z) * (a.z - b.z))
            return if (dist <= 0.0) null else metres * 100.0 / dist
        }

        val step = 0.05
        val depth = DEPTH_SAMPLES_M.map { y -> cmPerPx(Vec3(centre, y - step, 0.0), Vec3(centre, y + step, 0.0)) }
        val farY = DEPTH_SAMPLES_M.last()
        val lateral = cmPerPx(Vec3(centre - step, farY, 0.0), Vec3(centre + step, farY, 0.0))

        val ball = Vec3(centre, farY, 1.0)
        val ballCapture = cam.focalPx * BALL_DIAMETER_M / cam.depth(ball)

        // Court-aware crop of the far quarter: its horizontal extent in the frame, clamped to it.
        val cropStartY = COURT_LENGTH_M * 0.75
        val corners = listOf(Vec3(left, cropStartY, 0.0), Vec3(right, cropStartY, 0.0), Vec3(left, COURT_LENGTH_M, 0.0), Vec3(right, COURT_LENGTH_M, 0.0))
        val xs = corners.mapNotNull { cam.project(it)?.x }
        val frameWidth = resolution.captureWidthPx.toDouble()
        val cropWidth = if (xs.size == corners.size) {
            (xs.max().coerceAtMost(frameWidth) - xs.min().coerceAtLeast(0.0)).coerceIn(1.0, frameWidth)
        } else {
            frameWidth
        }
        val cropScale = min(1.0, resolution.modelWidthPx / max(cropWidth, 1.0))

        return PlacementReport(
            mount = mount,
            lens = lens,
            court = court,
            pitchDeg = pitchDeg,
            floorVisible = floorVisible(cam, court),
            nearCornersVisible = cam.sees(Vec3(left, 0.0, 0.0)) && cam.sees(Vec3(right, 0.0, 0.0)),
            farCornersVisible = cam.sees(Vec3(left, COURT_LENGTH_M, 0.0)) && cam.sees(Vec3(right, COURT_LENGTH_M, 0.0)),
            depthCmPerPx = depth,
            lateralCmPerPxFar = lateral,
            ballPxFarCapture = ballCapture,
            ballPxFarModel = ballCapture * scale,
            ballPxFarEndCrop = ballCapture * cropScale,
        )
    }
}
