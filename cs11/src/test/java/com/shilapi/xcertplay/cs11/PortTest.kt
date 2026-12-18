package com.shilapi.xcertplay.cs11

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.view.View
import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.cs11.Option.*
import com.shilapi.xcertplay.location.AndroidCarPlayLocationProvider
import com.shilapi.xcertplay.network.*
import com.shilapi.xcertplay.transport.LockdownPairRecord
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class)
class PortTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun kitkatOffersOneScaledCanvasWithTheSavedCarButton() {
        val options = Options(app)
        val icon = VehicleIcon(app).load()
        assertTrue(icon.data.isNotEmpty())
        val base = cs11Config("HuaPlay", "02:00:00:00:00:02", "02:00:00:00:00:01", true)
        assertEquals(1280, options.canvas(DisplayMode.HD).widthPixels)
        for (key in listOf(GPS, START, BLUETOOTH, GRACE, HEVC, BUFFERED)) assertEquals("0", options[key])
        options.save(LABEL, "My car")
        options.save(SCALE, "75")
        options.save(FPS, "45")
        options.save(LENGTH, "240")
        options.save(DOCK, "2")
        options.save(TOP, "10")
        options.save(RHD, "1")
        options.save(CALL_RATE, "1")
        options.save(CLEAR_NAV, "1")
        options.save(HEVC, "1")
        options.save(BUFFERED, "1")
        val saved = Options(app)
        val usb = saved.offer(base, DisplayMode.HD, icon, false, false)
        assertTrue(usb.rightHandDrive && usb.callAtCallRate && usb.speechWithout8And16Khz)
        assertFalse(usb.hevc)
        val wireless = saved.offer(base, DisplayMode.HD, icon, true, true)
        assertFalse(wireless.callAtCallRate || wireless.speechWithout8And16Khz)
        assertTrue(wireless.hevc)
        val info = AirPlayInfoPlist.build(usb)
        assertEquals("My car", info["oemIconLabel"])
        assertEquals(true, info["oemIconVisible"])
        assertTrue("mainBufferedInfo" in info)
        val display = (info["displays"] as List<*>).single() as Map<*, *>
        assertEquals(960, display["widthPixels"])
        assertEquals(540, display["heightPixels"])
        assertEquals(45, display["maxFPS"])
        assertEquals(240, display["widthPhysical"])
        assertEquals(54, usb.main.safeArea!!.top)
        assertEquals(AirPlayInfoPlist.DOCK_EDGE_BOTTOM, usb.main.viewAreas!!.single().dockEdge)
    }

    @Test fun measuredWindowKeepsTouchAndNegotiatedCanvasInSync() {
        val o = Options(app)
        o.save(SHAPE, "1")
        o.save(TOP, "10")
        val mode = DisplayMode.HD
        val canvas = o.canvas(mode, 1280, 650)
        assertEquals(1280, canvas.widthPixels)
        assertEquals(650, canvas.heightPixels)
        assertEquals(65, canvas.safeArea!!.top)
        assertEquals(720, o.canvas(mode).heightPixels)
        o.save(SCALE, "75")
        assertEquals(488, o.canvas(mode, 1280, 650).heightPixels)
        o.save(SHAPE, "2")
        val square = o.canvas(mode, 1280, 650)
        assertEquals(540, square.widthPixels)
        assertEquals(square.widthPixels, square.heightPixels)
        o.save(CORNERS, SQUARE_CORNERS.toString())
        val straight = o.canvas(mode)
        assertNull(straight.safeArea)
        assertTrue(straight.mainDisplayDisableSafeArea)
        assertEquals(true, straight.mainDisplayCornerMasks)
        assertFalse(straight.useIphoneCornerMask)
        o.save(CORNERS, "-1")
        val native = o.canvas(mode)
        assertTrue(native.useIphoneCornerMask)
        assertFalse(native.safeAreaDrawOutside!!)
        o.save(CORNERS, "24")
        assertNotNull(o.canvas(mode).safeArea)
    }

    @Test fun localFolderSupportsPickerFreeExchangeWithoutOverwritingFiles() {
        val documents = LocalDocuments(app)
        val options = Options(app)
        options.save(BRIGHTNESS, "17")
        val first = documents.save(EXPORT, options.export())
        val second = documents.save(EXPORT, options.export())
        assertNotEquals(first, second)
        documents.save(REPORT, "report")
        val image = java.io.File(documents.directory, "car.PNG").apply { writeText("test") }
        java.io.File(documents.directory, "private.pk8").writeText("test")
        java.io.File(documents.directory, "large.json").writeText("x".repeat(32769))
        assertEquals(listOf(image), documents.choices(ICON))
        assertEquals(setOf(first, second), documents.choices(IMPORT).toSet())
        assertTrue(runCatching { documents.input(ICON, first) }.isFailure)
        assertTrue(runCatching { documents.input(IMPORT, java.io.File(app.filesDir, "out.json")) }.isFailure)
        options.save(BRIGHTNESS, "0")
        val uri = documents.input(IMPORT, first)
        options.restore(app.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
        assertEquals("17", options[BRIGHTNESS])
    }

    @Test fun noSecretsOrConsentsTravelWithTheBackupAndBadFilesDoNotPartiallyApply() {
        val o = Options(app)
        Option.entries.forEach { assertTrue(it.name, it.valid(it.initial)) }
        o.save(BRIGHTNESS, "-17")
        o.save(NAV_DB, "-10")
        o.save(GPS, "1")
        o.save(LABEL, "private")
        val doc = o.export()
        assertFalse("private" in doc || "GPS" in doc || "START" in doc || "MIC" in doc)
        o.save(BRIGHTNESS, "0")
        o.save(GPS, "0")
        o.restore(doc)
        assertEquals("-17", o[BRIGHTNESS])
        assertFalse(o.enabled(GPS))
        val bad = """{"format":"huaplay-cs11-1","BRIGHTNESS":"22","NAV_DB":"1000"}"""
        assertTrue(runCatching { o.restore(bad) }.isFailure)
        assertEquals("-17", o[BRIGHTNESS])
        assertFalse(LENGTH.valid("103"))
        assertFalse(LABEL.valid("bad\u0000name"))
    }

    @Test fun savedCredentialsRequireSamePeerNetworkAndTransport() {
        val phone = TrustedPhone(app)
        phone.connected("A", "home", 0, "secret")
        assertEquals("secret", phone.password("A", "home", 0))
        assertNull(phone.password("B", "home", 0))
        assertNull(phone.password("A", "home", 1))
        assertNull(phone.password("A", "road", 0))
        phone.connected(null, "", 0, null)
        assertTrue(phone.lastUsb)
        phone.forget()
        assertNull(phone.address)
        assertNull(phone.password("A", "home", 0))
    }

    @Test fun migratesOldUsbRecordKeepsEightAndForgetsOnlyOne() {
        val store = ReceiverStore(app)
        val edit = app.getSharedPreferences("wired", Context.MODE_PRIVATE).edit()
        edit.putString("host", "old").putString("system", "system").putString("mac", "mac")
        repeat(6) { edit.putString(it.toString(), "AA==") }
        edit.commit()
        fun key(n: Int) = byteArrayOf(n.toByte())
        fun save(n: Int) = store.save(LockdownPairRecord.restore("h$n", "system", "mac",
            key(n), key(1), key(2), key(3), key(4), key(5)))
        save(1)
        assertEquals("old", store.load(key(0))?.hostId)
        for (i in 2..8) save(i)
        assertNull(store.load(key(0)))
        assertEquals("h1", store.load(key(1))?.hostId)
        assertEquals("h8", store.load()?.hostId)
        store.clear(key(8))
        assertEquals("h7", store.load()?.hostId)
        assertEquals("h1", store.load(key(1))?.hostId)
    }

    @Test fun oldPlatformServicesCanBeQueriedWithoutNewAndroidApis() {
        AndroidCarPlayLocationProvider(app).close()
        ManualHotspotInterfaces(app).use { it.sample() }
        if (WifiDirectSupport.available(app)) WifiP2pGroupManager(app).close()
        val media = KitKatMedia(null, DisplayMode.HD.display(), Options(app), false,
            app.getSystemService(Context.AUDIO_SERVICE) as AudioManager, {}, { fail(it) })
        assertFalse(media.hasVideoOutput(110))
        media.foreground(false)
        media.foreground(true)
        media.close()
    }

    @Test fun directOutputAndLiveDiagnosticsDoNotLaunchAnotherActivity() {
        val options = Options(app)
        options.save(DIRECT, "1")
        val activity = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        val screen = activity.get()
        val root = screen.findViewById<android.view.ViewGroup>(android.R.id.content)
        assertTrue((root.getChildAt(0) as android.view.ViewGroup).getChildAt(0) is android.view.SurfaceView)
        val panel = SettingsPanel(screen, options, { "current" }, {})
        panel.diagnostics(live = true)
        val live = ShadowAlertDialog.getLatestAlertDialog()
        assertNotEquals(View.VISIBLE, live.getButton(android.app.AlertDialog.BUTTON_POSITIVE).visibility)
        assertNotEquals(View.VISIBLE, live.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).visibility)
        live.dismiss()
        panel.diagnostics()
        val idle = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals(View.VISIBLE, idle.getButton(android.app.AlertDialog.BUTTON_POSITIVE).visibility)
        assertEquals(View.VISIBLE, idle.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).visibility)
        idle.dismiss()
        activity.pause().stop().destroy()
    }

    @Test fun settingsAreReachableAndSaveWithoutStartingAConnection() {
        val activity = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        val root = activity.get().findViewById<View>(android.R.id.content)
        val views = arrayListOf<View>()
        root.findViewsWithText(views, app.getString(R.string.settings_settings), View.FIND_VIEWS_WITH_TEXT)
        views.single().performClick()
        fun choose(label: Int) {
            val list = ShadowAlertDialog.getLatestAlertDialog().listView
            val index = (0 until list.count).first { list.adapter.getItem(it).toString().startsWith(app.getString(label)) }
            assertTrue(list.performItemClick(null, index, list.adapter.getItemId(index)))
        }
        choose(R.string.settings_display)
        choose(R.string.settings_dock)
        val choices = ShadowAlertDialog.getLatestAlertDialog().listView
        assertTrue(choices.performItemClick(null, 2, choices.adapter.getItemId(2)))
        assertEquals("2", Options(app)[DOCK])
        assertFalse(Cs11Activity.busy)
        activity.pause().stop().destroy()
    }
}
