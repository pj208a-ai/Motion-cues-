// SPDX-FileCopyrightText: 2026 David Ventura
// SPDX-License-Identifier: GPL-3.0-only

package dev.davidv.motionsickness.settings

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * - [White]: light dots, for dark content.
 * - [Black]: dark dots, for light content.
 * - [Both]: light dots with a soft dark halo, visible on any background.
 */
enum class DotColor { White, Black, Both }

/** Placement and size behavior of the cue field. */
enum class CueMode { Uniform, Focus, Edges }

data class CueSettings(
    val dotColor: DotColor,
    val mode: CueMode,
    val autoDetection: Boolean = false,
) {
    companion object {
        // Uniform keeps the first-run experience visibly populated on the full display.
        val DEFAULT = CueSettings(
            dotColor = DotColor.White,
            mode = CueMode.Uniform,
            autoDetection = false,
        )
    }
}

private val DOT_COLOR = stringPreferencesKey("dot_color")
private val MODE = stringPreferencesKey("mode")
private val AUTO_DETECTION = booleanPreferencesKey("auto_detection")

fun parseCueSettings(prefs: Preferences): CueSettings = CueSettings(
    dotColor = prefs[DOT_COLOR]?.let { DotColor.valueOf(it) } ?: CueSettings.DEFAULT.dotColor,
    mode = prefs[MODE]?.let { CueMode.valueOf(it) } ?: CueSettings.DEFAULT.mode,
    autoDetection = prefs[AUTO_DETECTION] ?: CueSettings.DEFAULT.autoDetection,
)

fun writeCueSettings(prefs: MutablePreferences, settings: CueSettings) {
    prefs[DOT_COLOR] = settings.dotColor.name
    prefs[MODE] = settings.mode.name
    prefs[AUTO_DETECTION] = settings.autoDetection
}
