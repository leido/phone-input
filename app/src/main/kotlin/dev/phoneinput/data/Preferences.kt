// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

enum class Handedness { Right, Left }

data class Settings(
    val touchpadSpeed: Float = 1f,
    val handedness: Handedness = Handedness.Right,
    val haptics: Boolean = true,
    val keepAwake: Boolean = true,
    val edgeProtection: Boolean = false,
    /** Text goes to the PC as it is typed (the PC types it or, where it can't, pastes each pause). */
    val liveText: Boolean = true,
    /** 整段发送 puts the text on the PC's clipboard and presses paste; keystrokes type it key by key. */
    val pasteText: Boolean = true,
    /** Two fingers scroll like a mouse wheel instead of like a screen. */
    val traditionalScroll: Boolean = false,
)

/** What the user chose, in DataStore. Every change is written through [set]. */
class Preferences(private val context: Context) {
    private object Keys {
        val speed = floatPreferencesKey("touchpad_speed")
        val leftHanded = booleanPreferencesKey("left_handed")
        val haptics = booleanPreferencesKey("haptics")
        val keepAwake = booleanPreferencesKey("keep_awake")
        val edgeProtection = booleanPreferencesKey("edge_protection")
        val liveText = booleanPreferencesKey("live_text")
        val pasteText = booleanPreferencesKey("paste_text")
        val traditionalScroll = booleanPreferencesKey("traditional_scroll")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            touchpadSpeed = (p[Keys.speed] ?: 1f).coerceIn(0.5f, 2.5f),
            handedness = if (p[Keys.leftHanded] == true) Handedness.Left else Handedness.Right,
            haptics = p[Keys.haptics] ?: true,
            keepAwake = p[Keys.keepAwake] ?: true,
            edgeProtection = p[Keys.edgeProtection] ?: false,
            liveText = p[Keys.liveText] ?: true,
            pasteText = p[Keys.pasteText] ?: true,
            traditionalScroll = p[Keys.traditionalScroll] ?: false,
        )
    }

    suspend fun setSpeed(speed: Float) = context.dataStore.edit { it[Keys.speed] = speed.coerceIn(0.5f, 2.5f) }
    suspend fun setHandedness(h: Handedness) = context.dataStore.edit { it[Keys.leftHanded] = h == Handedness.Left }
    suspend fun setHaptics(on: Boolean) = context.dataStore.edit { it[Keys.haptics] = on }
    suspend fun setKeepAwake(on: Boolean) = context.dataStore.edit { it[Keys.keepAwake] = on }
    suspend fun setEdgeProtection(on: Boolean) = context.dataStore.edit { it[Keys.edgeProtection] = on }
    suspend fun setLiveText(on: Boolean) = context.dataStore.edit { it[Keys.liveText] = on }
    suspend fun setPasteText(on: Boolean) = context.dataStore.edit { it[Keys.pasteText] = on }
    suspend fun setTraditionalScroll(on: Boolean) = context.dataStore.edit { it[Keys.traditionalScroll] = on }

}
