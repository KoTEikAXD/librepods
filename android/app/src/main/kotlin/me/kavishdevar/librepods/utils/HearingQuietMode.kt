/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.BuildConfig
import me.kavishdevar.librepods.presentation.activities.MainActivity

internal interface TestQuietMode {
    suspend fun begin(): Boolean
    fun end()
}

/** Never change the global filter or another mode's policy. Android combines active rules. */
@RequiresApi(36)
internal class HearingQuietMode(
    context: Context,
    private val notifications: NotificationManager = checkNotNull(context.getSystemService(NotificationManager::class.java)),
) : TestQuietMode {
    private val app = context.applicationContext
    private val alarms = checkNotNull(app.getSystemService(AlarmManager::class.java))
    private val condition = Uri.Builder().scheme("condition").authority(app.packageName)
        .appendPath("hearing-check").build()
    private val component = ComponentName(app, MainActivity::class.java)
    // A replacement screen can inherit our rule after a process restart. Its
    // lease must survive that restart and reject the previous screen's cleanup.
    private val leases by lazy { app.getSharedPreferences("hearing_quiet_lease", Context.MODE_PRIVATE) }
    private data class Lease(val id: String, val token: String)
    private var owned: Lease? = null

    private fun rule() = AutomaticZenRule.Builder(NAME, condition)
        .setConfigurationActivity(component)
        .setType(AutomaticZenRule.TYPE_OTHER)
        .setTriggerDescription("During LibrePods hearing and ear tip checks")
        .setManualInvocationAllowed(false)
        .setEnabled(true)
        .setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        .setZenPolicy(ZenPolicy.Builder().disallowAllSounds().allowAlarms(true).allowMedia(true)
            .allowPriorityChannels(false).showPeeking(false).showFullScreenIntent(false)
            .showLights(false).showInAmbientDisplay(false).build())
        .build()

    private fun matches(rule: AutomaticZenRule) =
        rule.conditionId == condition && rule.configurationActivity == component

    private fun signal(id: String, state: Int) = notifications.setAutomaticZenRuleState(
        id, Condition(condition, NAME, state, Condition.SOURCE_CONTEXT))

    // This alarm survives process death. Refresh the deadline only on explicit
    // stage starts. A single ear is bounded to seven minutes.
    private fun timeout(id: String, token: String, retry: Boolean = false) = PendingIntent.getBroadcast(app, 0,
        Intent(app, HearingQuietTimeout::class.java)
            .setData(condition.buildUpon().appendPath(id).appendPath(token).build())
            .putExtra(RETRY, retry),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun findOrCreate(): String? {
        val rules = notifications.automaticZenRules.filterValues(::matches)
        if (rules.isEmpty()) return notifications.addAutomaticZenRule(rule())
        return rules.entries.singleOrNull()?.takeIf { it.value.isEnabled }?.key
    }

    // The KTX editor discards commit's result. A failed write must leave the previous alarm in charge.
    @SuppressLint("UseKtx")
    private fun persistLease(id: String, token: String): Boolean = leases.edit().putString(id, token).commit()

    private fun arm(id: String, alreadyActive: Boolean): Boolean {
        val previous = leases.getString(id, null)
        if (alreadyActive && previous == null) return true
        if (previous != null && previous == owned?.token && !alreadyActive) return false
        val token = UUID.randomUUID().toString()
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + TIMEOUT_MS, timeout(id, token))
        if (!persistLease(id, token)) {
            // commit() updates memory even on disk failure. Keep the prior
            // owner and its alarm able to release a rule between stages.
            leases.edit { putString(id, previous) }
            alarms.cancel(timeout(id, token))
            return false
        }
        owned = Lease(id, token)
        if (previous != null) alarms.cancel(timeout(id, previous))
        if (!alreadyActive) signal(id, Condition.STATE_TRUE)
        return true
    }

    override suspend fun begin(): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!notifications.isNotificationPolicyAccessGranted) return@withContext owned == null
            // A cancelled screen can return from the rule lookup after its replacement starts.
            val id = synchronized(leases) {
                ensureActive()
                val found = findOrCreate() ?: return@withContext false
                val alreadyActive = active(found)
                ensureActive()
                if (!arm(found, alreadyActive)) return@withContext false
                found
            }
            // Do not override a manual dismissal or start playback ahead of Android.
            repeat(12) {
                if (active(id)) return@withContext true
                delay(50)
            }
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (expected: RuntimeException) {
            Log.w(TAG, "Quiet mode unavailable (${expected.javaClass.simpleName})")
            false
        }
    }

    private fun active(id: String) = notifications.getAutomaticZenRuleState(id) == Condition.STATE_TRUE

    override fun end() {
        val lease = owned ?: return
        owned = null
        expire(lease.id, lease.token)
    }

    fun onTimeout(intent: Intent) {
        val parts = intent.data?.pathSegments ?: return
        if (parts.size == 3 && parts.first() == "hearing-check")
            expire(parts[1], parts[2], retryOnFailure = !intent.getBooleanExtra(RETRY, false))
    }

    fun expire(id: String, token: String, retryOnFailure: Boolean = false) = synchronized(leases) {
        if (leases.getString(id, null) != token) return@synchronized
        try {
            val rule = notifications.getAutomaticZenRule(id)
            if (rule != null && matches(rule)) signal(id, Condition.STATE_FALSE)
            leases.edit { remove(id) }
            alarms.cancel(timeout(id, token))
        } catch (denied: SecurityException) {
            releaseFailed(denied)
        } catch (expected: RuntimeException) {
            releaseFailed(expected)
            // Screen cleanup still has its original alarm. At delivery that one-shot
            // alarm is gone, so allow one retry for the same lease only.
            if (retryOnFailure && leases.getString(id, null) == token) {
                try {
                    alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + RETRY_MS, timeout(id, token, retry = true))
                } catch (expectedAlarmFailure: RuntimeException) {
                    Log.w(TAG, "Could not schedule quiet mode cleanup (${expectedAlarmFailure.javaClass.simpleName})")
                }
            }
        }
    }

    private fun releaseFailed(error: RuntimeException) {
        Log.w(TAG, "Could not release hearing quiet mode (${error.javaClass.simpleName})")
    }

    private companion object {
        const val NAME = "LibrePods hearing checks"
        const val TAG = "HearingQuietMode"
        const val TIMEOUT_MS = 9 * 60_000L
        const val RETRY_MS = 60_000L
        const val RETRY = "retry"
    }
}

class HearingQuietTimeout : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.HEARING_BENCH || Build.VERSION.SDK_INT < 36) return
        HearingQuietMode(context).onTimeout(intent)
    }
}
