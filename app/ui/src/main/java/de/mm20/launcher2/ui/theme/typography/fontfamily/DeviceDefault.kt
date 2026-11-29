package de.mm20.launcher2.ui.theme.typography.fontfamily

import android.content.Context
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import de.mm20.launcher2.ui.R

// Orb / Omarchnix typography pairing:
// - Big Display / Clock ONLY: Michelangelus (OrbDisplaySerifFontFamily)
// - All UI / Search / Titles / Labels: IBM Plex Sans (OrbBodyFontFamily)
val OrbDisplaySerifFontFamily = FontFamily(
    Font(R.font.orb_michelangelus_regular, FontWeight.Thin),
    Font(R.font.orb_michelangelus_regular, FontWeight.ExtraLight),
    Font(R.font.orb_michelangelus_regular, FontWeight.Light),
    Font(R.font.orb_michelangelus_regular, FontWeight.Normal),
    Font(R.font.orb_michelangelus_regular, FontWeight.Medium),
    Font(R.font.orb_michelangelus_bold, FontWeight.SemiBold),
    Font(R.font.orb_michelangelus_bold, FontWeight.Bold),
    Font(R.font.orb_michelangelus_bold, FontWeight.ExtraBold),
    Font(R.font.orb_michelangelus_bold, FontWeight.Black),
)

val OrbBodyFontFamily = FontFamily(
    Font(R.font.orb_ibm_plex_sans_regular, FontWeight.Thin),
    Font(R.font.orb_ibm_plex_sans_regular, FontWeight.ExtraLight),
    Font(R.font.orb_ibm_plex_sans_regular, FontWeight.Light),
    Font(R.font.orb_ibm_plex_sans_regular, FontWeight.Normal),
    Font(R.font.orb_ibm_plex_sans_medium, FontWeight.Medium),
    Font(R.font.orb_ibm_plex_sans_bold, FontWeight.SemiBold),
    Font(R.font.orb_ibm_plex_sans_bold, FontWeight.Bold),
    Font(R.font.orb_ibm_plex_sans_bold, FontWeight.ExtraBold),
    Font(R.font.orb_ibm_plex_sans_bold, FontWeight.Black),
)

val OrbMonoFontFamily = FontFamily(
    Font(R.font.orb_lilex_regular, FontWeight.Thin),
    Font(R.font.orb_lilex_regular, FontWeight.ExtraLight),
    Font(R.font.orb_lilex_regular, FontWeight.Light),
    Font(R.font.orb_lilex_regular, FontWeight.Normal),
    Font(R.font.orb_lilex_medium, FontWeight.Medium),
    Font(R.font.orb_lilex_bold, FontWeight.SemiBold),
    Font(R.font.orb_lilex_bold, FontWeight.Bold),
    Font(R.font.orb_lilex_bold, FontWeight.ExtraBold),
    Font(R.font.orb_lilex_bold, FontWeight.Black),
)

fun getDeviceHeadlineFontFamily(context: Context): FontFamily = OrbBodyFontFamily

fun getDeviceBodyFontFamily(context: Context): FontFamily = OrbBodyFontFamily
