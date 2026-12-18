package com.shilapi.xcertplay.cs11

import android.app.Application
import android.os.Build
import android.view.KeyEvent
import android.widget.Button
import com.shilapi.xcertplay.hud.CarPlayCallCard
import com.shilapi.xcertplay.hud.CarPlayCallState
import com.shilapi.xcertplay.iap2.message.Iap2Messages
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import org.robolectric.shadows.ShadowAlertDialog
import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.orchestration.*
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class)
class KitKatActivityTest {
    @Test fun diagnosticScreenStartsWithoutAuthentication() {
        assertEquals(19, Build.VERSION.SDK_INT)
        val activity = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        assertFalse(activity.get().isFinishing)
        assertEquals("HuaPlay CS11", activity.get().title.toString())
        assertEquals("HuaPlay", activity.get().getString(R.string.receiver_name))
        assertEquals(ReceiverStore(activity.get()).identity().pairingId, ReceiverStore(activity.get()).identity().pairingId)
        activity.pause().stop().destroy()
    }

    @Test fun bothControllersCanOpenAndCloseWithoutApi21Services() {
        val app = RuntimeEnvironment.getApplication()
        val store = ReceiverStore(app)
        for (mode in CarPlayTransport.entries) {
            val config = CarPlayRuntimeConfig(
                mfiTarget = MfiTarget.LOCAL, transport = mode,
                identification = Iap2IdentificationConfig("HuaPlay", "CS11", "HuaPlay", "test", "1", "1", 3),
                wirelessHotspotMode = WirelessHotspotMode.EXISTING_WIFI,
                existingWifiSsid = "test", existingWifiPassphrase = "test-wifi",
            )
            val airplay = cs11Config("HuaPlay", "02:00:00:00:00:02", "02:00:00:00:00:01", true)
                .forTransport(mode == CarPlayTransport.WIRELESS)
            val formats = AirPlayInfoPlist.build(airplay)["audioFormats"] as List<*>
            for (kind in listOf("telephony", "speechRecognition")) {
                val entry = formats.filterIsInstance<Map<*, *>>().single { it["audioType"] == kind }
                val bits = entry["audioInputFormats"] as Int
                assertEquals(bits, entry["audioOutputFormats"])
                assertEquals(0x70000000, bits and 0x70000000)
                assertEquals(0x154, bits and 0x154)
            }
            val controller = CarPlayController(app, config, airplay, store.identity(), store.pairings(),
                object : AirPlaySessionListener {}, CarPlayMediaEngine(object : MediaSink {}, airplay.microphone), {})
            val incoming = CarPlayController::class.java.getDeclaredMethod("onRouteFrame", Iap2Frame::class.java)
                .apply { isAccessible = true }
            fun call(status: Int) {
                incoming.invoke(controller, Iap2Messages.buildRaw(CarPlayCallState.CALL_STATE_UPDATE) {
                    u8(2, status)
                    string(4, "test-call")
                })
            }
            call(2)
            assertEquals(CarPlayCallCard.Phase.RINGING, controller.legacyCallPhase())
            call(4)
            assertEquals(CarPlayCallCard.Phase.ACTIVE, controller.legacyCallPhase())
            call(0)
            assertNull(controller.legacyCallPhase())
            incoming.invoke(controller, Iap2Messages.buildRaw(0x5202) {
                u16(1, 7)
                u8(3, 2)
                string(4, "中山路")
            })
            incoming.invoke(controller, Iap2Messages.buildRaw(0x5201) {
                u8(1, 1)
                u32(10, 350)
                u16(13, 7)
            })
            val next = requireNotNull(controller.legacyGuidance()?.turn)
            assertEquals(103, clusterArrow(next))
            assertEquals(350, next.distanceMeters)
            assertEquals("中山路", next.road)
            incoming.invoke(controller, Iap2Messages.buildRaw(0x5201) { u8(1, 0) })
            assertNull(controller.legacyGuidance()?.turn)
            incoming.invoke(controller, Iap2Messages.buildRaw(0x5001) {
                group(0) {
                    string(1, "曲目")
                    string(12, "歌手")
                }
            })
            incoming.invoke(controller, Iap2Messages.buildRaw(0x5001) { group(1) { u8(0, 1) } })
            assertEquals(Track("曲目", "歌手", "", true), Track.from(controller.nowPlayingSnapshot()))
            controller.start()
            controller.close()
            assertTrue(controller.isClosed())
        }
    }

    @Test fun defaultOfferIs720pAt30FramesOnBothTransports() {
        val config = cs11Config("test", "02:00:00:00:00:02", "02:00:00:00:00:01", true)
        for (wireless in listOf(false, true)) {
            val info = AirPlayInfoPlist.build(config.forTransport(wireless))
            val display = (info["displays"] as List<*>).single() as Map<*, *>
            assertEquals(1280, display["widthPixels"])
            assertEquals(720, display["heightPixels"])
            assertEquals(30, display["maxFPS"])
        }
    }

    @Test fun modesAnnounceTheSelectedCanvasAndFrameLimit() {
        for (mode in DisplayMode.entries) {
            val config = cs11Config("test", "02:00:00:00:00:02", "02:00:00:00:00:01", false, mode)
            val display = (AirPlayInfoPlist.build(config)["displays"] as List<*>).single() as Map<*, *>
            assertEquals(mode.width, display["widthPixels"])
            assertEquals(mode.height, display["heightPixels"])
            assertEquals(mode.fps, display["maxFPS"])
        }
    }

    @Test fun largerCanvasesKeepMusicAndNavigationAudioOnBothTransports() {
        for (wireless in listOf(false, true)) {
            fun offer(mode: DisplayMode) = AirPlayInfoPlist.build(
                cs11Config("test", "02:00:00:00:00:02", "02:00:00:00:00:01", true, mode)
                    .forTransport(wireless))
            val base = offer(DisplayMode.HD)
            for (mode in listOf(DisplayMode.HD_PLUS, DisplayMode.FULL_HD)) {
                val info = offer(mode)
                assertEquals(30, mode.fps)
                assertEquals(base["audioFormats"], info["audioFormats"])
                assertEquals(base["audioLatencies"], info["audioLatencies"])
                val types = (info["audioFormats"] as List<*>).map { (it as Map<*, *>)["audioType"] }
                assertTrue("media" in types && "alert" in types)
            }
        }
    }

    @Test fun qualityDialogSavesHighResolutionAndCanRestore720p() {
        for (mode in listOf(DisplayMode.STANDARD, DisplayMode.HD_PLUS, DisplayMode.FULL_HD, DisplayMode.HD)) {
            val screen = Robolectric.buildActivity(Cs11Activity::class.java).setup()
            val matches = arrayListOf<android.view.View>()
            screen.get().window.decorView.findViewsWithText(matches, "中控画质", android.view.View.FIND_VIEWS_WITH_TEXT)
            val button = matches.single() as Button
            button.performClick()
            val list = ShadowAlertDialog.getLatestAlertDialog().listView
            val saved = screen.get().getSharedPreferences("cs11_output", 0)
            val previous = saved.getString("mode", null) ?: DisplayMode.HD.name
            assertEquals(previous, DisplayMode.entries[list.checkedItemPosition].name)
            assertEquals(mode.label, list.adapter.getItem(mode.ordinal))
            assertTrue(list.performItemClick(null, mode.ordinal, list.adapter.getItemId(mode.ordinal)))
            assertEquals(mode.name, saved.getString("mode", null))
            assertTrue(button.text.endsWith(mode.label))
            screen.pause().stop().destroy()
        }
    }

    @Test fun navigationSubmitsOnlyKnownTurnsAndStopsOnce() {
        val adapter = DimOutput(RuntimeEnvironment.getApplication())
        val target = com.ecarx.xui.adaptapi.diminteraction.DimInteraction.output
        val turn = com.shilapi.xcertplay.hud.BydAppleManeuver(180, 2, 0, "平安路", 540, 3800)
        assertNull(clusterArrow(turn.copy(type = 255)))
        val snapshot = com.shilapi.xcertplay.hud.LegacyGuidance(turn)
        assertTrue(adapter.send(requireNotNull(ClusterGuidance.from(snapshot))))
        assertEquals(103, target.icon)
        assertEquals("平安路", target.road)
        assertEquals(180, target.distance)
        assertEquals(3800, target.remaining)
        assertEquals(540, target.seconds)
        val previous = target.stopped
        adapter.clear()
        adapter.clear()
        assertEquals(previous + 1, target.stopped)
    }

    @Test fun duplicatedMediaBroadcastDoesNotCancelSeekOrSuppressRapidPhysicalPresses() {
        val sources = WheelSources()
        val events = mutableListOf<Int>()
        fun send(at: Long, broadcast: Boolean, action: Int) {
            val key = KeyEvent(at, at, action, KeyEvent.KEYCODE_MEDIA_NEXT, 0)
            assertTrue(sources.dispatch(key, broadcast) { events += action; true })
        }
        send(100, false, 0)
        send(120, true, 0)
        send(125, true, 1)
        assertEquals(listOf(0), events)
        send(130, false, 1)
        send(150, false, 0)
        send(160, false, 1)
        send(300, true, 0)
        send(310, true, 1)
        send(301, true, 0)
        send(330, true, 1)
        assertEquals(listOf(0, 1, 0, 1, 0, 1), events)
        sources.clear()
        send(340, false, 0)
        assertEquals(7, events.size)
    }

    @Test fun foregroundRetryAndAutomaticHotspotRequireLocalOptIn() {
        val settings = Options(RuntimeEnvironment.getApplication())
        assertFalse(settings.enabled(Option.RECONNECT))
        assertTrue(settings.number(Option.LINK) != AUTO_HOTSPOT)
        assertTrue(Option.LINK.valid("3"))
        assertFalse(Option.LINK.valid("4"))
        assertFalse(Option.LINK.portable)
        assertFalse(Option.RECONNECT.portable)
    }

    @Suppress("DEPRECATION")
    @Test fun changedTrackDropsReusedArtworkUntilNewTransferArrives() {
        val app = RuntimeEnvironment.getApplication()
        val audio = app.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val manager = app.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val notifications = org.robolectric.Shadows.shadowOf(manager)
        val stream = java.io.ByteArrayOutputStream()
        val image = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
        val art = com.shilapi.xcertplay.transport.Iap2ArtworkTransfer(3, stream.toByteArray())
        MusicOutput(app, audio).use { remote ->
            val track = Track("first", "artist", "album", true)
            val next = track.copy(title = "second")
            remote.send(track, art)
            assertNotNull(notifications.getNotification(MusicOutput.MUSIC).largeIcon)
            remote.send(next, art)
            assertNull(notifications.getNotification(MusicOutput.MUSIC).largeIcon)
            remote.send(next, art.copy())
            assertNotNull(notifications.getNotification(MusicOutput.MUSIC).largeIcon)
        }
    }

    @Test fun musicNotificationClearsWhenPausedAndClosed() {
        val app = RuntimeEnvironment.getApplication()
        val audio = app.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val manager = app.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val notifications = org.robolectric.Shadows.shadowOf(manager)
        MusicOutput(app, audio).use { remote ->
            val playing = Track("曲目", "歌手", "专辑", true)
            remote.send(playing)
            val notification = notifications.getNotification(MusicOutput.MUSIC)
            assertEquals("曲目", notification.extras.getString("android.title"))
            assertEquals("歌手", notification.extras.getString("android.text"))
            remote.send(playing.copy(playing = false))
            assertNull(notifications.getNotification(MusicOutput.MUSIC))
            remote.send(playing)
        }
        assertNull(notifications.getNotification(MusicOutput.MUSIC))
    }

    @Test fun deniedPermissionOmitsEveryInputOffer() {
        val config = cs11Config("test", "02:00:00:00:00:02", "02:00:00:00:00:01", false)
        val formats = AirPlayInfoPlist.build(config)["audioFormats"] as List<*>
        assertTrue(formats.none { (it as Map<*, *>).containsKey("audioInputFormats") })
    }

    @Test fun localTrackProbeDoesNotRequirePairingAndTimesOut() {
        val screen = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        val activity = screen.get()
        val views = arrayListOf<android.view.View>()
        activity.window.decorView.findViewsWithText(views, "仪表导航", android.view.View.FIND_VIEWS_WITH_TEXT)
        (views.single() as Button).performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick()
        val manager = activity.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val notifications = org.robolectric.Shadows.shadowOf(manager)
        assertEquals("HuaPlay 测试", notifications.getNotification(MusicOutput.MUSIC).extras.getString("android.title"))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(11, java.util.concurrent.TimeUnit.SECONDS)
        assertNull(notifications.getNotification(MusicOutput.MUSIC))
        dialog.dismiss()
        screen.pause().stop().destroy()
    }

    @Test fun wheelProbeIsLocalAndStopsWhenDismissed() {
        val activity = Robolectric.buildActivity(Cs11Activity::class.java).setup()
        val screen = activity.get()
        val next = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT)
        assertFalse(screen.handleWheel(next))
        val matches = arrayListOf<android.view.View>()
        screen.window.decorView.findViewsWithText(matches, "音频与方向盘", android.view.View.FIND_VIEWS_WITH_TEXT)
        (matches.single() as Button).performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(dialog.isShowing)
        assertTrue(screen.handleWheel(next))
        assertFalse(screen.handleWheel(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
        dialog.dismiss()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(screen.handleWheel(next))
        activity.pause().stop().destroy()
    }

    @Test fun badOrIncompleteFilesLeaveNoIdentity() {
        val app = RuntimeEnvironment.getApplication()
        val store = ReceiverStore(app)
        if (store.provisioned()) return
        assertThrows(IllegalArgumentException::class.java) {
            store.install { ByteArray(16_385).inputStream() }
        }
        assertThrows(Exception::class.java) {
            store.install { byteArrayOf(0).inputStream() }
        }
        assertFalse(store.provisioned())
        assertFalse(java.io.File(app.filesDir, "staging").exists())
    }
}
