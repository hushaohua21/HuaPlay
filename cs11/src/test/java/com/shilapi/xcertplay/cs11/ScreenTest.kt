package com.shilapi.xcertplay.cs11

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import java.io.File
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Native screenshot renderer runs on a newer SDK. KitKatActivityTest exercises API 19 itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "land-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenTest {
    @Test fun coverIsSampledAndBadImagesAreIgnored() {
        val image = Bitmap.createBitmap(1024, 512, Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream()
        image.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        val cover = requireNotNull(decodeCover(bytes.toByteArray()))
        assertTrue(cover.width in 1..192 && cover.height * 2 == cover.width)
        assertTrue(decodeCover(ByteArray(1024 * 1024 + 1)) == null)
        assertTrue(decodeCover(byteArrayOf(1, 2, 3)) == null)
    }

    @Test fun cropClampsToEdgesAndSavesOnlyAfterConfirmation() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val store = VehicleIcon(app)
        val original = store.load().data
        val image = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.RED)
        Canvas(image).drawRect(200f, 0f, 400f, 200f, android.graphics.Paint().apply {
            color = android.graphics.Color.BLUE
        })
        val file = File(app.cacheDir, "wide.png")
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val crop = VehicleCrop(app, store.decodeImage(android.net.Uri.fromFile(file)))
        crop.zoom(150)
        crop.move(999f, -999f)
        assertTrue(original.contentEquals(store.load().data))
        store.save(crop.result())
        val bytes = store.load().data
        val saved = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertTrue(saved.width == 192 && saved.height == 192)
        assertTrue(saved.getPixel(0, 0) == android.graphics.Color.BLUE)
        crop.move(-999f, 999f)
        assertTrue(crop.result().getPixel(191, 191) == android.graphics.Color.RED)
        store.reset()
        assertTrue(original.contentEquals(store.load().data))
    }

    @Test fun largeText() = screenshots(listOf(Triple("compact", 640, 360), Triple("full", 1024, 600), Triple("cs11", 1280, 650),
        Triple("rtl", 800, 480), Triple("light", 1024, 600)))

    @Test @Config(qualifiers = "land-xhdpi")
    fun highDensity() = screenshots(listOf(Triple("dense", 960, 640)))

    private fun screenshots(sizes: List<Triple<String, Int, Int>>) {
        val folder = File("build/reports/cs11").apply { mkdirs() }
        for ((name, width, height) in sizes) {
            Options(org.robolectric.RuntimeEnvironment.getApplication()).save(Option.THEME, if (name == "light") "2" else "1")
            val controller = Robolectric.buildActivity(Cs11Activity::class.java)
            if (name == "rtl") {
                val app = org.robolectric.RuntimeEnvironment.getApplication().applicationInfo
                app.flags = app.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            }
            val resources = controller.get().resources
            val config = Configuration(resources.configuration).apply {
                fontScale = 1.5f
                val locale = if (name == "rtl") Locale("ar") else Locale.SIMPLIFIED_CHINESE
                setLocale(locale)
                setLayoutDirection(locale)
            }
            @Suppress("DEPRECATION")
            resources.updateConfiguration(config, resources.displayMetrics)
            controller.setup()
            val root = controller.get().findViewById<View>(android.R.id.content)
            root.layoutDirection = config.layoutDirection
            fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
            fun render(view: View, file: String, w: Int = width, h: Int = height) {
                view.layoutDirection = config.layoutDirection
                view.measure(exact(w), exact(h))
                view.layout(0, 0, w, h)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                File(folder, file).outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                bitmap.recycle()
            }
            render(root, "$name.png", width, height)
            val sample = com.shilapi.xcertplay.glance.CarPlayGlance.Snapshot(true, 1, distanceMeters = 350,
                road = if (name == "rtl") "شارع النخيل" else "中山大道", remainingMeters = 12800,
                remainingSeconds = 1380, song = "HuaPlay · CS11", playing = true)
            val widget = NavigationWidgetUpdater.views(controller.get(), sample)
                .apply(controller.get(), android.widget.FrameLayout(controller.get()))
            val density = resources.displayMetrics.density
            render(widget, "widget-$name.png", ((if (name == "compact") 250 else 400) * density).toInt(),
                (160 * density).toInt())
            val matches = arrayListOf<View>()
            root.findViewsWithText(matches, resources.getString(R.string.settings_open_after_boot),
                View.FIND_VIEWS_WITH_TEXT)
            val toggle = matches.single() as android.widget.CheckBox
            val bounds = android.graphics.Rect()
            toggle.getDrawingRect(bounds)
            (root as android.view.ViewGroup).offsetDescendantRectToMyCoords(toggle, bounds)
            assertTrue("Startup control outside $name viewport: $bounds",
                android.graphics.Rect(0, 0, width, height).contains(bounds))
            matches.clear()
            root.findViewsWithText(matches, resources.getString(R.string.settings_settings), View.FIND_VIEWS_WITH_TEXT)
            matches.single().performClick()
            val settings = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            render(settings.window!!.decorView, "settings-$name.png")
            val list = settings.listView
            val index = (0 until list.count).first { list.adapter.getItem(it) == resources.getString(R.string.settings_display) }
            assertTrue(list.performItemClick(null, index, list.adapter.getItemId(index)))
            val display = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            render(display.window!!.decorView, "display-$name.png")
            display.dismiss()
            val options = Options(controller.get())
            val panel = SettingsPanel(controller.get(), options, { "" }, {})
            panel.category(R.string.settings_connection)
            val connection = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            render(connection.window!!.decorView, "connection-$name.png")
            connection.dismiss()
            panel.edit(Option.GRACE) {}
            val grace = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            render(grace.window!!.decorView, "background-$name.png")
            grace.dismiss()
            panel.localFiles(EXPORT)
            val files = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            render(files.window!!.decorView, "files-$name.png")
            files.dismiss()
            val icon = VehicleIcon(controller.get()).load().data
            SettingsPanel(controller.get(), Options(controller.get()), { "" }, {}).crop(
                android.graphics.BitmapFactory.decodeByteArray(icon, 0, icon.size))
            val crop = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            render(crop.window!!.decorView, "crop-$name.png")
            crop.dismiss()
            matches.clear()
            root.findViewsWithText(matches, "中控画质", View.FIND_VIEWS_WITH_TEXT)
            matches.single().performClick()
            val quality = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            quality.listView.setSelection(DisplayMode.HD_PLUS.ordinal)
            render(quality.window!!.decorView, "quality-$name.png")
            quality.dismiss()
            matches.clear()
            root.findViewsWithText(matches, "音频与方向盘", View.FIND_VIEWS_WITH_TEXT)
            matches.single().performClick()
            val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            dialog.dispatchKeyEvent(android.view.KeyEvent(1, 2, android.view.KeyEvent.ACTION_DOWN, 0, 0, 0, 0, 342))
            render(dialog.window!!.decorView, "siri-$name.png")
            dialog.dismiss()
            matches.clear()
            root.findViewsWithText(matches, resources.getString(R.string.nav_preview), View.FIND_VIEWS_WITH_TEXT)
            matches.single().performClick()
            val preview = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            render(preview.window!!.decorView, "navigation-$name.png")
            preview.dismiss()
            controller.pause().stop().destroy()
        }
    }
}
