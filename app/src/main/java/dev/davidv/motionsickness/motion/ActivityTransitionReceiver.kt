// SPDX-FileCopyrightText: 2026 David Ventura
// SPDX-License-Identifier: GPL-3.0-only

package dev.davidv.motionsickness.motion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

/**
 * Receives Google Play Services vehicle entry/exit transitions and forwards them to the
 * foreground service. The Transition API itself does not require a signed-in Google account;
 * it does require a functioning Google Play Services installation and ACTIVITY_RECOGNITION
 * permission.
 */
class ActivityTransitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        result.transitionEvents.forEach { event ->
            if (event.activityType != DetectedActivity.IN_VEHICLE) return@forEach

            val action = when (event.transitionType) {
                com.google.android.gms.location.ActivityTransition.ACTIVITY_TRANSITION_ENTER ->
                    MotionCuesService.ACTION_VEHICLE_ENTER
                com.google.android.gms.location.ActivityTransition.ACTIVITY_TRANSITION_EXIT ->
                    MotionCuesService.ACTION_VEHICLE_EXIT
                else -> return@forEach
            }

            val serviceIntent = Intent(context, MotionCuesService::class.java).setAction(action)
            try {
                ContextCompat.startForegroundService(context, serviceIntent)
            } catch (_: IllegalStateException) {
                // Android may deny a background foreground-service start on some OS builds.
                // The active foreground monitor or the location fallback can still handle it.
            }
        }
    }
}
