package com.shilapi.xcertplay.cs11

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.shilapi.xcertplay.glance.CarPlayGlance.Snapshot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], application = Application::class)
class WidgetTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun showsTurnAndSongThenClearsPrivateDetailsAndReturnsToProjection() {
        val snapshot = Snapshot(true, 1, distanceMeters = 355, road = "中山路",
            remainingMeters = 12500, remainingSeconds = 720, song = "Song", playing = true)
        val view = NavigationWidgetUpdater.views(app, snapshot).apply(app, FrameLayout(app))
        fun label(id: Int) = view.findViewById<TextView>(id)
        assertNotNull(view.findViewById<ImageView>(R.id.widget_arrow).drawable)
        assertEquals("中山路", label(R.id.widget_road).text)
        assertEquals(app.getString(R.string.widget_distance_meters, 360), label(R.id.widget_distance).text)
        assertTrue(label(R.id.widget_eta).text.contains(app.getString(R.string.widget_minutes, 12)))
        assertTrue(label(R.id.widget_song).text.contains("Song"))
        view.performClick()
        assertEquals(Cs11Activity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
        NavigationWidgetUpdater.views(app, Snapshot(connected = true)).reapply(app, view)
        assertEquals(app.getString(R.string.widget_no_route), label(R.id.widget_road).text)
        assertEquals(View.GONE, label(R.id.widget_eta).visibility)
        NavigationWidgetUpdater.views(app, Snapshot()).reapply(app, view)
        assertEquals(app.getString(R.string.widget_not_connected), label(R.id.widget_road).text)
        assertEquals(View.GONE, label(R.id.widget_song).visibility)
        assertTrue(label(R.id.widget_song).text.isEmpty())
        assertTrue(label(R.id.widget_eta).text.isEmpty())
    }

    @Test fun kitkatCanLoadEveryDirectionAsAnImage() {
        val arrows = (0..53).flatMap { turn -> listOf(0, 1).map { NavigationWidgetUpdater.arrow(turn, it) } }.toSet()
        assertEquals(11, arrows.size)
        for (id in arrows) assertNotNull(app.resources.getDrawable(id))
    }
}
