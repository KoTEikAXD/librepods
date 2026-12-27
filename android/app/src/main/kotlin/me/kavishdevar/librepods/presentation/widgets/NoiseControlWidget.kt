/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

package me.kavishdevar.librepods.presentation.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.core.bluetooth.MacAddress
import me.kavishdevar.librepods.core.devices.AppleDevice
import me.kavishdevar.librepods.core.devices.ConnectionState
import me.kavishdevar.librepods.core.devices.Device
import me.kavishdevar.librepods.database.widget.WidgetConfigEntity
import me.kavishdevar.librepods.presentation.activities.MainActivity
import me.kavishdevar.librepods.presentation.overlays.ListeningModeSnapshot
import me.kavishdevar.librepods.services.LibrePodsService

class NoiseControlWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { id -> manager.updateAppWidget(id, views(context, id, displayed[id])) }
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        ids.forEach { targets.remove(it); displayed.remove(it) }
    }

    companion object {
        private val buttons = listOf(R.id.widget_off_button to 1, R.id.widget_transparency_button to 3,
            R.id.widget_adaptive_button to 4, R.id.widget_anc_button to 2)
        private const val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        // Main thread only. Keep the display values, never a service, device or old session.
        private data class Controls(val address: MacAddress, val modes: List<Int>, val selected: Int?, val pending: Boolean)
        private val targets = mutableMapOf<Int, MacAddress>()
        private val displayed = mutableMapOf<Int, Controls?>()

        internal fun configure(context: Context, configs: List<WidgetConfigEntity>) {
            targets.clear()
            val active = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, NoiseControlWidget::class.java))
            for ((id, address) in configs) if (id in active) targets[id] = address
            displayed.keys.retainAll(targets.keys)
        }

        internal fun publish(context: Context, devices: Map<MacAddress, Device<*, *, *>>) {
            for ((id, address) in targets) {
                val device = devices[address] as? AppleDevice
                val controls = if (device?.connectionState?.value == ConnectionState.CONNECTED) {
                    val snapshot = ListeningModeSnapshot(device.metadata.value, device.state.value, device.settings.value)
                    Controls(address, snapshot.modes, snapshot.mode, snapshot.pending)
                } else null
                if (id in displayed && displayed[id] == controls) continue
                AppWidgetManager.getInstance(context).updateAppWidget(id, views(context, id, controls))
                displayed[id] = controls
            }
        }

        private fun views(context: Context, id: Int, controls: Controls?) =
            RemoteViews(context.packageName, R.layout.noise_control_widget).apply {
                val message = when {
                    controls == null -> R.string.airpods_not_connected
                    controls.modes.isEmpty() -> R.string.not_supported
                    controls.selected == null -> R.string.listening_mode_reading
                    else -> null
                }
                setViewVisibility(R.id.widget_noise_message, if (message == null) View.GONE else View.VISIBLE)
                setViewVisibility(android.R.id.background, if (message == null) View.VISIBLE else View.GONE)
                if (message != null) {
                    setTextViewText(R.id.widget_noise_message, context.getString(message))
                    setOnClickPendingIntent(R.id.widget_noise_message, PendingIntent.getActivity(
                        context, 0, Intent(context, MainActivity::class.java), flags))
                    return@apply
                }
                if (controls == null) return@apply
                for ((code, button) in buttons.withIndex()) {
                    val (view, mode) = button
                    setViewVisibility(view, if (mode in controls.modes) View.VISIBLE else View.GONE)
                    if (mode !in controls.modes) continue
                    setFloat(view, "setAlpha", if (mode == controls.selected) 1f else 0.7f)
                    setCharSequence(view, "setStateDescription", when {
                        mode != controls.selected -> null
                        controls.pending -> context.getString(R.string.quick_setting_requested)
                        else -> context.getString(R.string.island_battery_current)
                    })
                    val action = Intent(context, LibrePodsService::class.java).apply {
                        action = "ACTION_SET_ANC_MODE"
                        data = Uri.parse("librepods://noise-control-widget/$id")
                        identifier = controls.address.value
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        putExtra("MAC_ADDRESS", controls.address.value)
                        putExtra("ANC_MODE", mode)
                    }
                    setOnClickPendingIntent(view, PendingIntent.getForegroundService(context, code, action, flags))
                }
            }
    }
}
