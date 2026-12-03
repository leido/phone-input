// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.os.VibrationEffect
import android.os.Vibrator

/** The pad's vocabulary of ticks (design §9.4), on whatever the phone offers. */
enum class Haptic { Click, Heavy, Tick, Double }

object Haptics {
    /** Whether the system's touch feedback is on (no point ticking otherwise). */
    fun tick(view: View, haptic: Haptic) {
        val vibrator = view.context.getSystemService(Vibrator::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && vibrator != null && vibrator.hasVibrator()) {
            val effect = when (haptic) {
                Haptic.Click -> VibrationEffect.EFFECT_CLICK
                Haptic.Heavy -> VibrationEffect.EFFECT_HEAVY_CLICK
                Haptic.Tick -> VibrationEffect.EFFECT_TICK
                Haptic.Double -> VibrationEffect.EFFECT_DOUBLE_CLICK
            }
            runCatching { vibrator.vibrate(VibrationEffect.createPredefined(effect)) }
            return
        }
        val constant = when (haptic) {
            Haptic.Click -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.Heavy -> HapticFeedbackConstants.LONG_PRESS
            Haptic.Tick -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) HapticFeedbackConstants.CLOCK_TICK else HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.Double -> HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    }
}
