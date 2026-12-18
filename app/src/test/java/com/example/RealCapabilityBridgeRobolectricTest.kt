package com.example

import android.app.Application
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.example.engine.DeviceSettingTarget
import com.example.engine.FuzzyMatcher
import com.example.engine.RealAndroidCapabilityBridge
import com.example.engine.RelationAliases
import com.example.system.DeviceController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Robolectric verification of real Android Intents dispatched by RealAndroidCapabilityBridge
 * plus contact relation alias and fuzzy matching utilities.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RealCapabilityBridgeRobolectricTest {

    private fun createBridge(): Pair<Application, RealAndroidCapabilityBridge> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = DeviceController(app)
        return app to RealAndroidCapabilityBridge(app, controller)
    }

    @Test
    fun `setSystemAlarm dispatches real AlarmClock ACTION_SET_ALARM intent`() {
        val (app, bridge) = createBridge()
        val result = bridge.setSystemAlarm(7, 15, "Morning")

        assertTrue(result.invoked)
        val started: Intent? = shadowOf(app).nextStartedActivity
        assertNotNull("Expected AlarmClock intent", started)
        assertEquals(AlarmClock.ACTION_SET_ALARM, started!!.action)
        assertEquals(7, started.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        assertEquals(15, started.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
        assertEquals("Morning", started.getStringExtra(AlarmClock.EXTRA_MESSAGE))
    }

    @Test
    fun `openPhoneDialer dispatches ACTION_DIAL with tel URI and marks openedForUser honestly`() {
        val (app, bridge) = createBridge()
        val result = bridge.openPhoneDialer("+919800000001", "Mom")

        assertTrue(result.invoked)
        assertTrue(result.openedForUser)
        assertFalse(result.verifiedCompleted)

        val started: Intent? = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_DIAL, started!!.action)
        assertEquals("tel:+919800000001", started.dataString)
    }

    @Test
    fun `openSettingsScreen dispatches exact Android Bluetooth and Display settings intents`() {
        val (app, bridge) = createBridge()

        val btResult = bridge.openSettingsScreen(DeviceSettingTarget.BLUETOOTH)
        assertTrue(btResult.invoked)
        assertTrue(btResult.openedForUser)
        assertFalse(btResult.verifiedCompleted)
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, shadowOf(app).nextStartedActivity?.action)

        val darkResult = bridge.openSettingsScreen(DeviceSettingTarget.DARK_MODE)
        assertTrue(darkResult.invoked)
        assertTrue(darkResult.openedForUser)
        assertFalse(darkResult.verifiedCompleted)
        assertEquals(Settings.ACTION_DISPLAY_SETTINGS, shadowOf(app).nextStartedActivity?.action)
    }

    @Test
    fun `openChromeSearchOrUrl dispatches valid Google search ACTION_VIEW intent`() {
        val (app, bridge) = createBridge()
        val result = bridge.openChromeSearchOrUrl("latest AI news", isDirectUrl = false)

        assertTrue(result.invoked)
        val started: Intent? = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started!!.action)
        assertTrue(started.dataString!!.startsWith("https://www.google.com/search?q="))
        assertTrue(started.dataString!!.contains("latest"))
    }

    @Test
    fun `openMapsNavigation dispatches navigation intent targeting destination`() {
        val (app, bridge) = createBridge()
        val result = bridge.openMapsNavigation("Mumbai")

        assertTrue(result.invoked)
        val started: Intent? = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started!!.action)
        assertTrue(
            "Expected Mumbai in Maps URI, got ${started.dataString}",
            started.dataString!!.contains("Mumbai", ignoreCase = true)
        )
    }

    @Test
    fun `createCalendarEvent dispatches real CalendarContract ACTION_INSERT intent`() {
        val (app, bridge) = createBridge()
        val start = 1_800_000_000_000L
        val end = start + 3_600_000L
        val result = bridge.createCalendarEvent("Dentist Appointment", start, end, "Clinic")

        assertTrue(result.invoked)
        val started: Intent? = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_INSERT, started!!.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, started.data)
        assertEquals("Dentist Appointment", started.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals(start, started.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
    }

    @Test
    fun `relation aliases and fuzzy matcher resolve casual names and typos`() {
        val momAliases = RelationAliases.expand("my mother")
        assertTrue(momAliases.contains("mom"))
        assertTrue(momAliases.contains("mother"))

        assertTrue(FuzzyMatcher.editDistance("wattsapp", "whatsapp") <= 2)
        assertTrue(FuzzyMatcher.editDistance("alaram", "alarm") <= 1)
    }

    @Test
    fun `openEmailCompose and shareText dispatch standard Android intents`() {
        val (app, bridge) = createBridge()

        val emailRes = bridge.openEmailCompose("test@example.com", "Hello", "Body text")
        assertTrue(emailRes.invoked)
        val emailIntent = shadowOf(app).nextStartedActivity
        assertNotNull(emailIntent)
        assertEquals(Intent.ACTION_SENDTO, emailIntent!!.action)
        assertTrue(emailIntent.dataString!!.startsWith("mailto:"))

        val shareRes = bridge.shareText("Summary text", "Subject")
        assertTrue(shareRes.invoked)
        val shareIntent = shadowOf(app).nextStartedActivity
        assertNotNull(shareIntent)
        assertEquals(Intent.ACTION_CHOOSER, shareIntent!!.action)
    }
}
