// SPDX-License-Identifier: GPL-3.0-or-later
//
// From NectarLink (© Bee / thtbee, GPL-3.0-or-later):
// android/app/src/main/kotlin/app/nectarlink/android/core/BackgroundAccess.kt (LocalNetwork)
package dev.phoneinput.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * The local network: Android 17 lets an app reach devices on it (the PC)
 * only with the user's permission. Without it every packet to the LAN is
 * dropped, and pairing and connecting simply time out.
 */
object LocalNetwork {
    /** Android 17's permission (API 37). Declared for older versions too, where it is granted at install. */
    const val PERMISSION: String = "android.permission.ACCESS_LOCAL_NETWORK"

    fun needed(): Boolean = Build.VERSION.SDK_INT >= 37

    fun granted(context: Context): Boolean =
        !needed() || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
}
