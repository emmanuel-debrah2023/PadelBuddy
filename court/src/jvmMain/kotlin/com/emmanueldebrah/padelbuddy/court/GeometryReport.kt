package com.emmanueldebrah.padelbuddy.court

import com.emmanueldebrah.padelbuddy.core.CourtSpec
import kotlin.math.roundToInt

/** The mounts named in ADR-002 and the capture-day ticket (PAD-10). */
val NAMED_MOUNTS = listOf(
    Mount("Tripod 1.5 m, 0.5 m behind glass", heightM = 1.5, setbackM = 0.5),
    Mount("Mesh 3.0 m, on the back wall", heightM = 3.0, setbackM = 0.1),
    Mount("Mesh 3.5 m, on the back wall", heightM = 3.5, setbackM = 0.1),
)

val LENSES = listOf(Lens.MAIN, Lens.ULTRAWIDE)

private val COURTS = listOf("Doubles 10×20" to CourtSpec.Doubles, "Singles 6×20" to CourtSpec.Singles)

/** Prints the PAD-2 tables as Markdown. */
fun main() {
    val res = Resolution()
    println("# Camera placement report (PAD-2)")
    println()
    println(
        "Pinhole model, camera centred across the court, tilted to show the most floor. " +
            "Video ${res.captureWidthPx}×${res.captureHeightPx} landscape, model input ${res.modelWidthPx} px wide. " +
            "Lens fields of view (horizontal × vertical): " +
            LENSES.joinToString("; ") { "${it.name} ${fmt(it.horizontalFovDeg, 1)}° × ${fmt(it.verticalFovDeg, 1)}°" } +
            ". Ball ${(PlacementCalculator.BALL_DIAMETER_M * 1000).roundToInt()} mm, measured at the far baseline 1 m up: " +
            "at full 1080p, with the whole frame scaled to the model input, and with only the far quarter of the court (15–20 m) cropped out and scaled to fit. " +
            "Players blocking each other and glass glare are not modelled.",
    )

    for ((label, court) in COURTS) {
        println()
        println("## $label")
        println()
        println(
            "| Mount | Lens | Tilt | Floor seen | Near corners | Far corners | Depth cm/px near · net · far | " +
                "Lateral cm/px far | Ball px far: 1080p · full frame · far-end crop |",
        )
        println("| --- | --- | --- | --- | --- | --- | --- | --- | --- |")
        for (mount in NAMED_MOUNTS) for (lens in LENSES) {
            println(row(PlacementCalculator.analyse(mount, lens, court, res)))
        }
    }

    println()
    println("## Smallest setback that shows all four corners (doubles)")
    println()
    println("| Height | Lens | Setback |")
    println("| --- | --- | --- |")
    for (height in listOf(1.5, 2.5, 3.5)) for (lens in LENSES) {
        val s = PlacementCalculator.minimumSetbackForCorners(height, lens, CourtSpec.Doubles)
        println("| ${fmt(height, 1)} m | ${lens.name} | ${s?.let { "${fmt(it, 1)} m" } ?: "over 20 m"} |")
    }

    println()
    println("## Best placement for the space behind the glass (doubles)")
    println()
    println(
        "Heights 1–5 m in 0.5 m steps, either lens. For each limit on setback: all four corners in frame first, " +
            "then the most floor, then the biggest ball at the far end after a far-end crop.",
    )
    println()
    println("| Space behind the glass | Best mount | Lens | Tilt | Floor seen | All corners | Ball px far: 1080p · full frame · far-end crop |")
    println("| --- | --- | --- | --- | --- | --- | --- |")
    val setbacks = listOf(0.1, 0.5, 1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 7.0)
    val sweep = buildList {
        for (h in (2..10).map { it * 0.5 }) for (s in setbacks) for (lens in LENSES) {
            add(PlacementCalculator.analyse(Mount("${fmt(h, 1)} m high, ${fmt(s, 1)} m back", h, s), lens, CourtSpec.Doubles, res))
        }
    }
    for (limit in listOf(0.1, 0.5, 1.0, 2.0, 3.0, 5.0)) {
        val best = sweep
            .filter { it.mount.setbackM <= limit + 1e-9 }
            .maxWith(
                compareBy<PlacementReport>(
                    { it.nearCornersVisible && it.farCornersVisible },
                    { (it.floorVisible * 1000).toInt() },
                    { it.ballPxFarEndCrop },
                ),
            )
        val corners = best.nearCornersVisible && best.farCornersVisible
        println(
            "| up to ${fmt(limit, 1)} m | ${best.mount.name} | ${best.lens.name} | ${fmt(best.pitchDeg, 1)}° | " +
                "${pct(best.floorVisible)} | ${yesNo(corners)} | ${ballCells(best)} |",
        )
    }
}

private fun row(r: PlacementReport): String =
    "| ${r.mount.name} | ${r.lens.name} | ${fmt(r.pitchDeg, 1)}° | ${pct(r.floorVisible)} | ${yesNo(r.nearCornersVisible)} | " +
        "${yesNo(r.farCornersVisible)} | ${r.depthCmPerPx.joinToString(" · ") { it?.let { v -> fmt(v, 1) } ?: "—" }} | " +
        "${r.lateralCmPerPxFar?.let { fmt(it, 1) } ?: "—"} | ${ballCells(r)} |"

private fun ballCells(r: PlacementReport) =
    "${fmt(r.ballPxFarCapture, 1)} · ${fmt(r.ballPxFarModel, 1)} · ${fmt(r.ballPxFarEndCrop, 1)}"

private fun yesNo(b: Boolean) = if (b) "Yes" else "No"

private fun pct(v: Double) = "${fmt(kotlin.math.floor(v * 1000) / 10, 1)}%"

private fun fmt(v: Double, decimals: Int): String = "%.${decimals}f".format(v)
