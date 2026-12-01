package pl.bartchez.jeepclusternavbridge.model

import android.graphics.Bitmap

data class NavInstruction(
    val sourcePackage: String,
    val distanceText: String,
    val distanceMeters: Double,
    val streetName: String,
    val cueText: String,
    val subText: String = "",
    val direction: ManeuverDirection = ManeuverDirection.UNKNOWN,
    val iconBitmap: Bitmap? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val isTest: Boolean = false
) {
    fun shortSummary(): String =
        "${direction.displayNamePl} | $distanceText | $streetName ($sourcePackage)"
}
