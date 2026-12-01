package pl.bartchez.jeepclusternavbridge.model

import androidx.annotation.DrawableRes
import androidx.car.app.navigation.model.Maneuver
import pl.bartchez.jeepclusternavbridge.R

enum class ManeuverDirection(
    val displayNamePl: String,
    val carAppManeuverType: Int,
    @DrawableRes val fallbackIconRes: Int
) {
    TURN_RIGHT(
        displayNamePl = "Skręt w prawo",
        carAppManeuverType = Maneuver.TYPE_TURN_NORMAL_RIGHT,
        fallbackIconRes = R.drawable.ic_nav_arrow_right
    ),
    TURN_LEFT(
        displayNamePl = "Skręt w lewo",
        carAppManeuverType = Maneuver.TYPE_TURN_NORMAL_LEFT,
        fallbackIconRes = R.drawable.ic_nav_arrow_left
    ),
    TURN_SLIGHT_RIGHT(
        displayNamePl = "Lekko w prawo",
        carAppManeuverType = Maneuver.TYPE_TURN_SLIGHT_RIGHT,
        fallbackIconRes = R.drawable.ic_nav_arrow_right
    ),
    TURN_SLIGHT_LEFT(
        displayNamePl = "Lekko w lewo",
        carAppManeuverType = Maneuver.TYPE_TURN_SLIGHT_LEFT,
        fallbackIconRes = R.drawable.ic_nav_arrow_left
    ),
    TURN_SHARP_RIGHT(
        displayNamePl = "Ostro w prawo",
        carAppManeuverType = Maneuver.TYPE_TURN_SHARP_RIGHT,
        fallbackIconRes = R.drawable.ic_nav_arrow_right
    ),
    TURN_SHARP_LEFT(
        displayNamePl = "Ostro w lewo",
        carAppManeuverType = Maneuver.TYPE_TURN_SHARP_LEFT,
        fallbackIconRes = R.drawable.ic_nav_arrow_left
    ),
    STRAIGHT(
        displayNamePl = "Jedź prosto",
        carAppManeuverType = Maneuver.TYPE_STRAIGHT,
        fallbackIconRes = R.drawable.ic_nav_arrow_straight
    ),
    ROUNDABOUT(
        displayNamePl = "Rondo",
        carAppManeuverType = Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW,
        fallbackIconRes = R.drawable.ic_nav_roundabout
    ),
    U_TURN(
        displayNamePl = "Zawróć",
        carAppManeuverType = Maneuver.TYPE_U_TURN_LEFT,
        fallbackIconRes = R.drawable.ic_nav_uturn
    ),
    DESTINATION(
        displayNamePl = "Cel podróży",
        carAppManeuverType = Maneuver.TYPE_DESTINATION,
        fallbackIconRes = R.drawable.ic_nav_destination
    ),
    UNKNOWN(
        displayNamePl = "Manewr",
        carAppManeuverType = Maneuver.TYPE_UNKNOWN,
        fallbackIconRes = R.drawable.ic_nav_arrow_straight
    );

    companion object {
        fun detectFromText(vararg parts: String?): ManeuverDirection {
            val combined = parts.filterNotNull().joinToString(" ").lowercase()
            return when {
                combined.contains("zawróć") || combined.contains("zawroc") ||
                    combined.contains("u-turn") || combined.contains("uturn") -> U_TURN

                combined.contains("rondo") || combined.contains("rondzie") ||
                    combined.contains("roundabout") -> ROUNDABOUT

                combined.contains("cel") || combined.contains("destination") ||
                    combined.contains("dotarłeś") || combined.contains("arrived") -> DESTINATION

                combined.contains("ostro w prawo") || combined.contains("sharp right") -> TURN_SHARP_RIGHT
                combined.contains("ostro w lewo") || combined.contains("sharp left") -> TURN_SHARP_LEFT

                combined.contains("lekko w prawo") || combined.contains("trzymaj się prawej") ||
                    combined.contains("slight right") || combined.contains("keep right") -> TURN_SLIGHT_RIGHT

                combined.contains("lekko w lewo") || combined.contains("trzymaj się lewej") ||
                    combined.contains("slight left") || combined.contains("keep left") -> TURN_SLIGHT_LEFT

                combined.contains("w prawo") || combined.contains("prawo") ||
                    combined.contains("right") -> TURN_RIGHT

                combined.contains("w lewo") || combined.contains("lewo") ||
                    combined.contains("left") -> TURN_LEFT

                combined.contains("prosto") || combined.contains("kontynuuj") ||
                    combined.contains("straight") || combined.contains("continue") -> STRAIGHT

                else -> UNKNOWN
            }
        }
    }
}
