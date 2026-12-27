package me.kavishdevar.librepods.presentation.widgets

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.ComponentName
import android.net.Uri
import android.view.View
import android.widget.TextView
import kotlinx.coroutines.flow.MutableStateFlow
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.core.bluetooth.MacAddress
import me.kavishdevar.librepods.core.bluetooth.aacp.types.ControlCommandIdentifier
import me.kavishdevar.librepods.core.devices.*
import me.kavishdevar.librepods.database.widget.WidgetConfigEntity
import me.kavishdevar.librepods.presentation.activities.publishNoiseControlWidget
import me.kavishdevar.librepods.services.LibrePodsService
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class NoiseControlWidgetTest {
    private val address = MacAddress("00:11:22:33:44:55")
    private val other = MacAddress("00:11:22:33:44:66")
    private val metadata = MutableStateFlow(AppleMetadata(model = AirPodsModel.AIRPODS_PRO_3))
    private val state = MutableStateFlow(AppleState(controlStates = mapOf(
        ControlCommandIdentifier.LISTENING_MODE to byteArrayOf(2),
        ControlCommandIdentifier.ALLOW_OFF_OPTION to byteArrayOf(1))))

    private fun pair() = mock(AppleDevice::class.java).also {
        `when`(it.metadata).thenReturn(metadata)
        `when`(it.state).thenReturn(state)
        `when`(it.settings).thenReturn(MutableStateFlow(AppleSettings()))
        `when`(it.connectionState).thenReturn(MutableStateFlow(ConnectionState.CONNECTED))
    }

    @After fun removeWidgets() {
        // The launcher is recreated between tests, while the provider can retain its last published values.
        NoiseControlWidget().onDeleted(RuntimeEnvironment.getApplication(), intArrayOf(11, 22))
    }

    @Test fun widgetTracksPendingModeAndOffAvailabilityAndRetiresControlsOnDisconnect() {
        val context = RuntimeEnvironment.getApplication()
        val host = shadowOf(AppWidgetManager.getInstance(context))
        host.bindAppWidgetId(11, ComponentName(context, NoiseControlWidget::class.java))
        val targets = listOf(WidgetConfigEntity(11, address))
        val pair = mapOf(address to pair())
        fun view(id: Int) = host.getViewFor(11).findViewById<View>(id)
        NoiseControlWidget.configure(context, targets)
        publishNoiseControlWidget(context, 11)
        assertEquals(View.VISIBLE, view(R.id.widget_noise_message).visibility)
        NoiseControlWidget.publish(context, pair)
        assertEquals(View.VISIBLE, view(R.id.widget_adaptive_button).visibility)
        assertEquals(1f, view(R.id.widget_anc_button).alpha, 0.01f)
        metadata.value = AppleMetadata(model = AirPodsModel.AIRPODS_PRO_1)
        state.value = state.value.copy(requestedControls = mapOf(
            ControlCommandIdentifier.LISTENING_MODE to byteArrayOf(3),
            ControlCommandIdentifier.ALLOW_OFF_OPTION to byteArrayOf(2)))
        NoiseControlWidget.publish(context, pair)
        assertEquals(View.GONE, view(R.id.widget_adaptive_button).visibility)
        assertEquals(View.GONE, view(R.id.widget_off_button).visibility)
        assertEquals(1f, view(R.id.widget_transparency_button).alpha, 0.01f)
        assertEquals(context.getString(R.string.quick_setting_requested), view(R.id.widget_transparency_button).stateDescription)
        assertTrue(view(R.id.widget_anc_button).alpha < 1f)
        NoiseControlWidget.publish(context, emptyMap())
        assertEquals(View.GONE, view(android.R.id.background).visibility)
        assertEquals(context.getString(R.string.airpods_not_connected), (view(R.id.widget_noise_message) as TextView).text)
        NoiseControlWidget.publish(context, pair)
        assertEquals(View.VISIBLE, view(android.R.id.background).visibility)
        assertEquals(View.GONE, view(R.id.widget_noise_message).visibility)
    }

    @Test fun eachWidgetRetainsItsOwnDeviceTargetWhenOtherWidgetsAreUpdated() {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val widget = NoiseControlWidget()
        for (id in listOf(11, 22)) shadowOf(manager).bindAppWidgetId(id, ComponentName(context, NoiseControlWidget::class.java))
        NoiseControlWidget.configure(context, listOf(WidgetConfigEntity(11, address), WidgetConfigEntity(22, other)))
        NoiseControlWidget.publish(context, mapOf(address to pair(), other to pair()))
        for (id in listOf(11, 22)) {
            val result = publishNoiseControlWidget(context, id)
            assertEquals(id, result.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
            assertNotNull(shadowOf(manager).getViewFor(id))
        }
        widget.onUpdate(context, manager, intArrayOf(22))
        val actions = mutableSetOf<PendingIntent>()
        for (widgetId in listOf(11, 22)) {
            for ((requestCode, mode) in listOf(1, 3, 4, 2).withIndex()) {
                val intent = Intent(context, LibrePodsService::class.java)
                    .setAction("ACTION_SET_ANC_MODE")
                    .setIdentifier(if (widgetId == 11) address.value else other.value)
                    .setData(Uri.parse("librepods://noise-control-widget/$widgetId"))
                val action = PendingIntent.getForegroundService(context, requestCode, intent,
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
                assertNotNull(action)
                val saved = shadowOf(requireNotNull(action)).savedIntent
                assertEquals(widgetId, saved.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
                assertEquals(intent.identifier, saved.getStringExtra("MAC_ADDRESS"))
                assertEquals(mode, saved.getIntExtra("ANC_MODE", -1))
                actions.add(action)
            }
        }
        assertEquals("Each widget and mode needs its own action", 8, actions.size)
    }
}
