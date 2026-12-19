package com.emmanueldebrah.padelbuddy.court

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * A point in court metres. x runs across the court (0 to 10 on the doubles
 * court), y runs along it from the camera's end (0 = near back wall, 20 = far
 * back wall), z is height above the floor.
 */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
}

data class Pixel(val x: Double, val y: Double)

/**
 * A phone lens described the way phones market them: by 35 mm-equivalent focal
 * length, which is defined on the 4:3 still frame. Video at 16:9 keeps the
 * sensor's full width and crops its height, so it keeps the stills' horizontal
 * field of view. [videoCrop] narrows both further (stabilisation crops ~10%).
 */
data class Lens(
    val name: String,
    val equivalentFocalMm: Double,
    val aspect: Double = 16.0 / 9.0,
    val videoCrop: Double = 1.0,
) {
    /** Horizontal half-angle tangent. */
    val tanHalfH: Double = (FULL_FRAME_DIAGONAL_MM * 0.8 / 2.0) / equivalentFocalMm / videoCrop

    /** Vertical half-angle tangent. */
    val tanHalfV: Double = tanHalfH / aspect

    val horizontalFovDeg: Double get() = degrees(2 * atan(tanHalfH))
    val verticalFovDeg: Double get() = degrees(2 * atan(tanHalfV))

    companion object {
        /** Diagonal of a 36 × 24 mm frame; 0.8 of it is the width of a 4:3 frame with the same diagonal. */
        const val FULL_FRAME_DIAGONAL_MM = 43.267

        val MAIN = Lens("Main 1x (26 mm)", 26.0)
        val ULTRAWIDE = Lens("Ultrawide 0.5x (13 mm)", 13.0)
    }
}

/**
 * A pinhole camera centred across the court, looking down the court and tilted
 * down by [pitchRad]. No roll, no yaw. Lens distortion is ignored: phones
 * correct ultrawide video to rectilinear, which is what this models.
 */
class PinholeCamera(
    val position: Vec3,
    val pitchRad: Double,
    val lens: Lens,
    val widthPx: Int,
    val heightPx: Int,
) {
    /** Focal length in pixels; the same both ways for square pixels. */
    val focalPx: Double = (widthPx / 2.0) / lens.tanHalfH

    private val cosP = cos(pitchRad)
    private val sinP = sin(pitchRad)

    /** Depth of [p] along the optical axis, in metres. Negative or zero means behind the camera. */
    fun depth(p: Vec3): Double {
        val d = p - position
        return d.y * cosP - d.z * sinP
    }

    /** Where [p] lands in the image, or null if it is behind the camera. May fall outside the frame. */
    fun project(p: Vec3): Pixel? {
        val d = p - position
        val zc = d.y * cosP - d.z * sinP
        if (zc <= 1e-9) return null
        val xc = d.x
        val yc = d.y * sinP + d.z * cosP
        return Pixel(widthPx / 2.0 + focalPx * xc / zc, heightPx / 2.0 - focalPx * yc / zc)
    }

    fun inFrame(px: Pixel?): Boolean =
        px != null && px.x >= 0.0 && px.x <= widthPx && px.y >= 0.0 && px.y <= heightPx

    fun sees(p: Vec3): Boolean = inFrame(project(p))
}

internal fun degrees(rad: Double) = rad * 180.0 / PI

internal fun radians(deg: Double) = deg * PI / 180.0

internal fun tanDeg(deg: Double) = tan(radians(deg))
