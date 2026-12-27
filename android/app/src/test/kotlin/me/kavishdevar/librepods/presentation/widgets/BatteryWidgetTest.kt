package me.kavishdevar.librepods.presentation.widgets

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.VectorDrawable
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.core.devices.Battery
import me.kavishdevar.librepods.core.devices.BatteryComponent
import me.kavishdevar.librepods.core.devices.BatteryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class BatteryWidgetTest {
    @Test fun headsetUsesOneGaugeAndSwitchingBackRestoresTheEarbudLayout() {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val host = shadowOf(manager)
        host.bindAppWidgetId(33, ComponentName(context, BatteryWidget::class.java))
        fun view() = host.getViewFor(33)
        fun checkColumns(visibility: Int) {
            assertEquals(visibility, view().findViewById<View>(R.id.right_battery_widget_container).visibility)
            assertEquals(visibility, view().findViewById<View>(R.id.case_battery_widget_container).visibility)
        }
        fun primaryIcon() = view().findViewById<ImageView>(R.id.primary_battery_widget_icon).drawable
        val headset = Battery(BatteryComponent.HEADSET, 73, BatteryStatus.CHARGING)
        BatteryWidget.publish(context, setOf(headset))
        checkColumns(View.GONE)
        assertTrue(primaryIcon() is BitmapDrawable)
        assertEquals("73%", view().findViewById<TextView>(R.id.left_battery_widget).text.toString())
        assertEquals(73, view().findViewById<ProgressBar>(R.id.left_battery_progress).progress)
        assertEquals(View.VISIBLE, view().findViewById<View>(R.id.left_charging_icon).visibility)

        BatteryWidget.publish(context, setOf(headset.copy(present = false)))
        checkColumns(View.GONE)
        assertEquals("—", view().findViewById<TextView>(R.id.left_battery_widget).text.toString())
        assertEquals(View.GONE, view().findViewById<View>(R.id.left_charging_icon).visibility)

        BatteryWidget.publish(context, setOf(Battery(BatteryComponent.RIGHT, 0, BatteryStatus.NOT_CHARGING)))
        checkColumns(View.VISIBLE)
        assertTrue(primaryIcon() is VectorDrawable)
        assertEquals("0%", view().findViewById<TextView>(R.id.right_battery_widget).text.toString())
        BatteryWidget.publish(context, emptySet())
    }

    @Test fun newWidgetsShowTheCurrentReadingEvenWithoutABatteryChange() {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val host = shadowOf(manager)
        fun add(id: Int) {
            host.bindAppWidgetId(id, ComponentName(context, BatteryWidget::class.java))
            BatteryWidget().onUpdate(context, manager, intArrayOf(id))
        }
        fun checkReading(id: Int, level: Int?) {
            val view = host.getViewFor(id)
            assertEquals(level?.let { "$it%" } ?: "—", view.findViewById<TextView>(R.id.left_battery_widget).text.toString())
            assertEquals(level ?: 0, view.findViewById<ProgressBar>(R.id.left_battery_progress).progress)
            assertEquals(if (level == null) View.GONE else View.VISIBLE, view.findViewById<View>(R.id.left_charging_icon).visibility)
        }
        add(11)
        checkReading(11, null)
        BatteryWidget.publish(context, setOf(Battery(BatteryComponent.LEFT, 64, BatteryStatus.CHARGING)))
        add(22)
        checkReading(11, 64)
        checkReading(22, 64)
        val emptyBud = Battery(BatteryComponent.LEFT, 0, BatteryStatus.CHARGING)
        BatteryWidget.publish(context, setOf(emptyBud))
        checkReading(11, 0)
        BatteryWidget.publish(context, setOf(emptyBud.copy(status = BatteryStatus.UNKNOWN)))
        checkReading(11, null)
        BatteryWidget.publish(context, emptySet())
        checkReading(11, null)
        checkReading(22, null)
    }
}
