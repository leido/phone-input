// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput

import android.app.Application
import dev.phoneinput.data.CoreBridge
import dev.phoneinput.data.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Owns the core bridge for the whole process. */
class PhoneInputApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val bridge by lazy { DebugLog.init(this); CoreBridge(this, appScope) }
    val preferences by lazy { Preferences(this) }
}
