package com.kreckapps.hapticinterface.model

/**
 * Per-axis machine travel in millimeters. The 204 mm defaults are a display
 * fallback until grblHAL reports $130, $131 and $132.
 */
data class MachineTravel(
    val xMm: Double = 204.0,
    val yMm: Double = 204.0,
    val zMm: Double = 204.0,
    val xReported: Boolean = false,
    val yReported: Boolean = false,
    val zReported: Boolean = false,
    val homingDirectionMask: Int = 0,
    val homingDirectionReported: Boolean = false
) {
    val allReported: Boolean get() = xReported && yReported && zReported
}
