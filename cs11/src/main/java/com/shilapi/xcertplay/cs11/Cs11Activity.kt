@file:Suppress("DEPRECATION")
package com.shilapi.xcertplay.cs11

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Intent
import android.graphics.Color
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.MediaCodecList
import android.net.Uri
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.content.res.Configuration
import android.graphics.SurfaceTexture
import android.view.MotionEvent
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import com.shilapi.xcertplay.*
import com.shilapi.xcertplay.cs11.Option.*
import android.view.View
import android.view.ViewGroup.LayoutParams.*
import android.view.WindowManager
import android.widget.*
import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.hud.BydAppleManeuver
import com.shilapi.xcertplay.hud.LegacyGuidance
import com.shilapi.xcertplay.media.CarPlayTouchMapper
import com.shilapi.xcertplay.media.CarPlayVideoLayout
import com.shilapi.xcertplay.orchestration.*
import com.shilapi.xcertplay.transport.*
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.UUID

internal fun cs11Config(name: String, id: String, bt: String, microphone: Boolean,
    mode: DisplayMode = DisplayMode.DEFAULT) =
    AirPlayConfig(name, id, bt, "950.7.1",
        mode.display(),
        microphone = microphone, microphoneOpus = microphone, opusOutput = true,
        model = "CS11", manufacturer = name, oemLabel = name)

/** Only an observed empty-to-one transition counts. Re-enumeration can change device names. */
internal class UsbInsertion {
    private var empty = false
    fun reset() { empty = false }
    fun observe(count: Int?): Boolean {
        val inserted = empty && count == 1
        empty = count == 0
        return inserted
    }
}

/** Back ends the session. An opt-in service can keep the transport and audio alive. */
class Cs11Activity : Activity() {
    private val receiverName get() = getString(R.string.receiver_name)
    private val store by lazy { ReceiverStore(this) }
    private val worker = Executors.newSingleThreadExecutor()
    private val usb get() = getSystemService(USB_SERVICE) as? UsbManager
    private val adapter get() = if (Build.VERSION.SDK_INT < 21) {
        runCatching { BluetoothAdapter.getDefaultAdapter() }.getOrNull()
    } else null
    private val ssid get() = runCatching {
        (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).connectionInfo
            ?.takeIf { it.ipAddress != 0 }?.ssid?.removeSurrounding("\"")
            ?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
    }.getOrNull()
    private var probe: BluetoothSocket? = null
    private var receiver: Closeable? = null
    private val session get() = Cs11Session.current?.takeIf { it.screen === this }
    private val controller get() = session?.controller
    private val sink get() = session?.sink
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val wheel = WheelKeys()
    private var foreground = false
    private var diagnostics: AlertDialog? = null
    private var diagnosticKey: TextView? = null
    private var offerVoiceKey: ((SiriKey?) -> Unit)? = null
    private val micAllowed get() = checkCallingOrSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    private lateinit var screen: View
    private lateinit var corners: CarPlayBlackCornerOverlay
    private var maskRevision = 0
    private lateinit var menu: ScrollView
    private lateinit var status: TextView
    private lateinit var info: TextView
    private lateinit var progress: TextView
    private lateinit var importButton: Button
    private var certificate: Uri? = null
    private var ready = false
    private var checkingHardware = false
    private val preferences by lazy { getSharedPreferences(OUTPUT_PREFS, MODE_PRIVATE) }
    private var displayMode = DisplayMode.DEFAULT
    private lateinit var quality: Button
    private lateinit var clusterReport: TextView
    private var cluster: ClusterLink? = null
    private val navigationEnabled get() = preferences.getBoolean("navigation", false) && hasNavigationAdapter()
    private val musicEnabled get() = preferences.getBoolean("music", false) && Build.VERSION.SDK_INT == 19

    private val options by lazy { Options(this) }
    private val trusted by lazy { TrustedPhone(this) }
    private val panel by lazy { SettingsPanel(this, options, ::report, ::changed) }
    private var picture: CarPlayPicture.Binding? = null
    private var surface: Surface? = null
    private lateinit var fps: TextView
    private var previousFrames = 0L
    private var lastFrames = 0L
    private var lastStage = "—"
    private var lastTransport = "—"
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var autoPending = false
    private var autoBluetooth = false
    private var autoAttempts = 0
    private var retryUsb: Boolean? = null
    private var retryStartup = false
    private var sleepingLink: SleepingLink? = null
    private var lastRetry = -60_000L
    private val insertion = UsbInsertion()
    private val watchUsb = object : Runnable {
        override fun run() {
            if (!foreground || !options.enabled(RECONNECT)) return
            val count = runCatching {
                usb?.deviceList?.values?.count { it.vendorId == 0x05ac }
            }.getOrNull()
            if (insertion.observe(count) && !busy && !autoPending && ready &&
                hasWindowFocus() && trusted.lastUsb && options.number(DEFAULT) != 1) {
                retryLostLink(true, inserted = true)
            }
            handler.postDelayed(this, 2000)
        }
    }

    internal fun retryLostLink(usb: Boolean, inserted: Boolean = false, startup: Boolean = false) {
        if (!foreground || busy || autoPending || !options.enabled(RECONNECT)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!inserted && now - lastRetry < 60_000L) return
        lastRetry = now
        retryUsb = usb
        retryStartup = startup
        autoPending = true
        autoAttempts = 0
        message(getString(R.string.settings_connecting))
        handler.postDelayed(autoTask, 2000)
    }
    private val autoTask = Runnable { attemptAuto() }
    private val systemNight get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    private var lightTheme = false
    private fun wantsLightTheme() = when (options.number(THEME)) {
        0 -> !systemNight
        2 -> true
        else -> false
    }
    private val backgroundColor get() = if (lightTheme) Color.rgb(242, 246, 249) else Color.rgb(16, 26, 38)
    internal val accentColor get() = if (lightTheme) Color.rgb(0, 96, 91) else Color.rgb(120, 221, 210)

    private val night by lazy {
        CarPlayNightModeController(AndroidAmbientLight(this), MainThreadNightModeScheduler(), systemNight, ::sendNight)
    }

    private fun sendNight(value: Boolean) {
        val session = controller?.activeAirPlaySession() ?: return
        worker.execute { if (!session.isClosed) session.setNightMode(value) }
    }

    private fun configureNight() {
        night.configure(listOf(CarPlayNightMode.SYSTEM, CarPlayNightMode.AMBIENT, CarPlayNightMode.DAY,
            CarPlayNightMode.NIGHT, CarPlayNightMode.SCHEDULE)[options.number(NIGHT)], systemNight,
            AmbientLightThreshold(options.number(LUX)), options.number(DELAY),
            CarPlayNightSchedule(options.number(BEGIN), options.number(END)))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        night.systemChanged(systemNight)
        if (!busy && !isFinishing && lightTheme != wantsLightTheme()) recreate()
    }

    private fun changed() {
        insertion.reset()
        handler.removeCallbacks(watchUsb)
        if (foreground && options.enabled(RECONNECT)) handler.postDelayed(watchUsb, 2000)
        if (menu.visibility == View.VISIBLE) {
            if (lightTheme != wantsLightTheme()) {
                recreate()
                return
            }
            systemBars()
            val root = screen.parent as FrameLayout
            if (directOutput(root) != (screen is SurfaceView)) setupVideo(root)
            fitScreen(root)
            refresh()
            message(getString(R.string.settings_reconnect))
        }
    }

    private fun report(): String = buildString {
        val canvas = projectionCanvas()
        appendLine("HuaPlay CS11 0.9")
        appendLine(info.text)
        appendLine(screen.javaClass.simpleName)
        appendLine("${canvas.widthPixels}×${canvas.heightPixels} @ ${canvas.fps}")
        appendLine("$lastTransport · ${session?.lastStage ?: lastStage} · frames=${sink?.frameCount() ?: lastFrames}")
        appendLine("MIC=${micAllowed && options.enabled(MIC)} · GPS=${options.enabled(GPS)}")
        appendLine("Audio=${options[MEDIA]} / ${options[NAV]} · dB=${options[NAV_DB]} / ${options[CALL_DB]}")
        appendLine(clusterReport.text)
        appendLine(session?.diagnostic() ?: Cs11Session.previousReport)
    }

    private val counter = object : Runnable {
        override fun run() {
            val count = sink?.frameCount() ?: return
            fps.text = "${count - previousFrames} FPS"
            previousFrames = count
            handler.postDelayed(this, 1000)
        }
    }

    private fun updateCounter() {
        handler.removeCallbacks(counter)
        fps.text = ""
        if (foreground && options.enabled(COUNTER) && sink != null) {
            previousFrames = sink?.frameCount() ?: 0L
            handler.postDelayed(counter, 1000)
        }
    }

    private fun quickMenu() {
        val actions = listOf(
            R.string.settings_resume, R.string.settings_night, R.string.settings_picture,
            R.string.settings_counter, R.string.settings_report, R.string.settings_home, R.string.settings_exit)
            .filter { it != R.string.settings_home || session?.canLeave == true }
            .filter { it != R.string.settings_picture || picture != null }
        AlertDialog.Builder(this).setTitle(R.string.settings_quick)
            .setItems(actions.map { getString(it) }.toTypedArray()) { _, index ->
                when (actions[index]) {
                    R.string.settings_night -> panel.edit(NIGHT) { configureNight() }
                    R.string.settings_picture -> panel.category(R.string.settings_picture, live = true)
                    R.string.settings_counter -> panel.edit(COUNTER, ::updateCounter)
                    R.string.settings_report -> panel.diagnostics(live = true)
                    R.string.settings_home -> moveTaskToBack(true)
                    R.string.settings_exit -> stop(getString(R.string.settings_exit))
                }
            }.show()
    }

    private fun directOutput(root: FrameLayout) = options.enabled(DIRECT) ||
        (root.isAttachedToWindow && !root.isHardwareAccelerated)

    private fun attachSurface(target: Surface?) {
        surface = target
        sink?.attach(target, screen is TextureView)
        if (target == null) return
        val session = controller?.activeAirPlaySession() ?: return
        worker.execute { if (!session.isClosed) session.sendCommand(mapOf("type" to "forceKeyFrame")) }
    }

    private fun setupVideo(root: FrameLayout) {
        if (::screen.isInitialized) {
            picture?.close()
            picture = null
            root.removeView(screen)
        }
        screen = if (directOutput(root)) SurfaceView(this).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) = attachSurface(holder.surface)
                override fun surfaceDestroyed(holder: SurfaceHolder) = attachSurface(null)
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            })
        } else TextureView(this).apply {
            picture = CarPlayPicture.Binding(this)
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) =
                    attachSurface(Surface(texture))
                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    val owned = surface
                    attachSurface(null)
                    owned?.release()
                    return true
                }
                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
                    if (texture === surfaceTexture) session?.textureUpdated()
                }
            }
        }
        root.addView(screen, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        var startY: Float? = null
        var consumed = false
        var fingers = 0
        screen.setOnTouchListener { view, event ->
            if (!foreground || controller == null) return@setOnTouchListener true
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                startY = null
                consumed = false
                fingers = options.number(SWIPE)
            }
            val contacts = CarPlayTouchMapper.contacts(event, view.width, view.height)
            if (fingers > 0 && event.pointerCount == fingers && !consumed) {
                if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) startY = event.y
                if (event.actionMasked == MotionEvent.ACTION_MOVE &&
                    event.y - (startY ?: event.y) > SWIPE_DP * resources.displayMetrics.density) {
                    consumed = true
                    controller?.sendTouch(contacts.map { it.copy(down = false) })
                    quickMenu()
                }
            } else startY = null
            if (!consumed) controller?.sendTouch(contacts)
            true
        }
    }

    private fun setupOverlays(root: FrameLayout) {
        corners = CarPlayBlackCornerOverlay(this)
        root.addView(corners, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitScreen(root) }
        root.post {
            if (!isFinishing && !isDestroyed && directOutput(root) && screen is TextureView) setupVideo(root)
        }
        fps = label(14f).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0x99000000.toInt())
        }
        root.addView(fps, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END))
    }

    private fun systemBars() {
        if (options.enabled(STATUS)) window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.systemUiVisibility = if (options.enabled(BARS))
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else View.SYSTEM_UI_FLAG_VISIBLE
    }

    private fun scheduleAuto(bluetooth: Boolean) {
        if (busy || !options.enabled(if (bluetooth) BLUETOOTH else START)) return
        autoPending = true
        retryUsb = null
        autoBluetooth = bluetooth
        autoAttempts = 0
        handler.removeCallbacks(autoTask)
        handler.postDelayed(autoTask, 800)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (Cs11BluetoothReceiver.matches(intent)) scheduleAuto(true)
        else if (intent.action == Intent.ACTION_MAIN && !foreground) scheduleAuto(false)
    }

    private fun cancelAuto() {
        handler.removeCallbacks(autoTask)
        if (autoPending) status.text = ""
        autoPending = false
        retryUsb = null
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelAuto()
        return super.dispatchTouchEvent(event)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun attemptAuto() {
        if (!autoPending || busy || !foreground || !ready) return cancelAuto()
        if (retryUsb != null && (!options.enabled(RECONNECT) || !hasWindowFocus())) return cancelAuto()
        val retry = retryUsb != null
        if (retry && retryStartup && trusted.lastUsb != retryUsb) return cancelAuto()
        val usbFirst = retryUsb ?: (!autoBluetooth && when (options.number(DEFAULT)) {
            1 -> false
            2 -> true
            else -> trusted.lastUsb
        })
        val attached = if (usbFirst) usb?.deviceList?.values?.singleOrNull { it.vendorId == 0x05ac } else null
        if (attached != null) {
            val automatic = retryUsb == true && trusted.lastUsb && Build.VERSION.SDK_INT < 21 &&
                usb?.hasPermission(attached) == true
            cancelAuto()
            if (automatic) start(retry = true)
            else if (!retry || !retryStartup) wired()
            else message("USB 未授权，请手动连接。")
            return
        }
        val link = options.number(LINK)
        val network = when (link) {
            1 -> trusted.network
            2, AUTO_HOTSPOT -> ""
            else -> ssid
        }
        val phone = trusted.address
        if (!usbFirst && phone != null && network != null &&
            runCatching { adapter?.bondedDevices?.any { it.address == phone } }.getOrNull() == true) {
            cancelAuto()
            val key = trusted.password(phone, network, link)
            if (retry && retryStartup && (options.enabled(ASK) || !trusted.used(link) ||
                    (link in 0..1 && key == null))) return message("请手动选择无线连接。")
            if (link == AUTO_HOTSPOT && trusted.used(link) && !trusted.network.isNullOrBlank() && !options.enabled(ASK))
                start(phone, requireNotNull(trusted.network), retry = retry)
            else if (link == 2 && !options.enabled(ASK)) start(phone, retry = retry)
            else if (options.enabled(ASK) || key == null) wireless()
            else start(phone, network, key, remember = true, retry = retry)
            return
        }
        if (++autoAttempts < 10 && (usbFirst || phone != null)) {
            message(getString(R.string.settings_connecting))
            handler.postDelayed(autoTask, 2000)
        } else {
            cancelAuto()
            refresh()
        }
    }

    internal fun saveLocal(documents: LocalDocuments, code: Int, body: String) {
        worker.execute {
            val saved = runCatching { documents.save(code, body) }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    val path = saved.getOrNull()?.path
                    message(if (path == null) getString(R.string.settings_failed)
                        else getString(R.string.settings_saved_path, path))
                }
            }
        }
    }

    internal fun fileResult(code: Int, uri: Uri) {
        if (code == ICON) {
            worker.execute {
                val result = runCatching { VehicleIcon(this).decodeImage(uri) }
                runOnUiThread {
                    if (!isDestroyed && !isFinishing) result.fold(panel::crop) { message(getString(R.string.settings_failed)) }
                }
            }
            return
        }
        val body = if (code == REPORT) report() else null
        worker.execute {
            val result = runCatching {
                when (code) {
                    IMPORT -> {
                        val json = requireNotNull(contentResolver.openInputStream(uri)).bufferedReader().use { input ->
                            val text = StringBuilder()
                            val buffer = CharArray(1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                require(count > 0 && text.length + count <= 32768)
                                text.append(buffer, 0, count)
                            }
                            text.toString()
                        }
                        return@runCatching json
                    }
                    else -> requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                        it.write(body ?: options.export())
                    }
                }
                null
            }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    val json = result.getOrNull()
                    when {
                        result.isFailure -> message(getString(R.string.settings_failed))
                        json != null -> panel.confirmImport(json)
                        else -> Toast.makeText(this, android.R.string.ok, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        lightTheme = wantsLightTheme()
        if (lightTheme) setTheme(android.R.style.Theme_Holo_Light_NoActionBar_Fullscreen)
        super.onCreate(state)
        wheel.reload(preferences)
        displayMode = DisplayMode.entries.firstOrNull { it.name == preferences.getString("mode", null) }
            ?: DisplayMode.DEFAULT
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setupVideo(root)
        setupOverlays(root)
        progress = label(18f).apply { setTextColor(Color.WHITE) }
        progress.gravity = Gravity.CENTER
        root.addView(progress, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        menu = ScrollView(this).apply { setBackgroundColor(this@Cs11Activity.backgroundColor) }
        val gap = (20 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(gap, gap, gap, gap)
        }
        column.addView(label(24f).apply { text = "$receiverName  /  CS11    ·    实验版" })
        val actions = LinearLayout(this)
        fun action(title: String, block: () -> Unit) {
            actions.addView(Button(this).apply {
                text = title
                setOnClickListener { runCatching(block).onFailure { status.text = "操作失败 · ${it.javaClass.simpleName}" } }
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }
        action("无线连接", ::wireless)
        action("USB 连接", ::wired)
        action("重新检测", ::refresh)
        column.addView(actions)
        column.addView(CheckBox(this).apply {
            setText(R.string.settings_open_after_boot)
            minimumHeight = (CONTROL_HEIGHT_DP * resources.displayMetrics.density).toInt()
            isChecked = Cs11BootReceiver.enabled(this@Cs11Activity)
            setOnCheckedChangeListener { _, checked ->
                Cs11BootReceiver.setEnabled(this@Cs11Activity, checked)
            }
        })
        status = label(17f).apply { setTextColor(accentColor) }
        column.addView(Button(this).apply {
            setText(R.string.settings_settings)
            setOnClickListener { panel.open() }
        })
        column.addView(status)
        info = label(16f)
        column.addView(info)
        column.addView(Button(this).apply {
            text = "音频与方向盘按键自检"
            setOnClickListener { checkAudio() }
        })
        quality = Button(this).apply {
            text = "中控画质 · ${displayMode.label}"
            setOnClickListener { chooseMode(root) }
        }
        column.addView(quality)
        column.addView(Button(this).apply {
            text = "仪表导航与音乐（实验性）"
            setOnClickListener { chooseCluster() }
        })
        column.addView(Button(this).apply {
            setText(R.string.nav_preview)
            setOnClickListener { showNavigationPreview(gap) }
        })
        clusterReport = label(15f)
        clusterReport.visibility = View.GONE
        column.addView(clusterReport)
        column.addView(label(15f).apply {
            setText(R.string.settings_steps)
        })
        importButton = Button(this).apply {
            text = "导入本地配件认证"
            setOnClickListener {
                AlertDialog.Builder(this@Cs11Activity).setTitle("导入已获授权的配件身份")
                    .setMessage("仅选择你有权使用的文件。先选 certificate.p7b，再选 identity.pk8。文件只保存在本机应用内，清除应用数据会同时删除认证和配对记录。")
                    .setPositiveButton("选择证书") { _, _ -> pick(CERTIFICATE) }
                    .setNegativeButton("取消", null).show()
            }
        }
        column.addView(importButton)
        menu.addView(column)
        root.addView(menu)
        setContentView(root)
        if (options.number(SCALE) != 100 || options.number(FPS) != 0) changed()
        if (state == null) {
            if (Cs11BluetoothReceiver.matches(intent)) scheduleAuto(true)
            else if (intent.action == Intent.ACTION_MAIN) scheduleAuto(false)
        }
    }

    // Freeze the advertised dimensions for a session, even when the returning window has changed.
    internal fun projectionCanvas(): AirPlayDisplayConfig {
        val root = screen.parent as FrameLayout
        return session?.canvas ?: options.canvas(displayMode, root.width, root.height)
    }

    internal fun updateCorners() {
        val revision = ++maskRevision
        val value = options.number(CORNERS)
        corners.radiusDp = if (value == CarPlayBlackCornerOverlay.IPHONE_MASK) 24 else value.coerceAtLeast(0)
        val source = if (value == CarPlayBlackCornerOverlay.IPHONE_MASK) controller?.activeIphoneCornerMask() else null
        if (source == null) {
            corners.setIphoneMask(null)
            return
        }
        val (active, bytes, width) = source
        worker.execute {
            val mask = runCatching { IphoneCornerMask.decode(bytes, width) }.getOrNull()
            runOnUiThread {
                if (maskRevision == revision && !isDestroyed && controller?.activeAirPlaySession() === active) {
                    corners.setIphoneMask(mask)
                } else mask?.blackPixels?.recycle()
            }
        }
    }

    private fun fitScreen(root: FrameLayout) {
        if (root.width == 0 || root.height == 0) return
        val canvas = projectionCanvas()
        val layout = CarPlayVideoLayout.fit(canvas.widthPixels, canvas.heightPixels, root.width, root.height)
        corners.setContentBounds(android.graphics.RectF(layout.left, layout.top,
            layout.left + layout.width, layout.top + layout.height))
        val title = "中控画质 · ${canvas.widthPixels}×${canvas.heightPixels} · ${canvas.fps} 帧"
        if (quality.text != title) quality.text = title
        if (screen.width != layout.width.toInt() || screen.height != layout.height.toInt()) {
            screen.layoutParams = FrameLayout.LayoutParams(layout.width.toInt(), layout.height.toInt(), Gravity.CENTER)
        }
    }

    private fun chooseMode(root: FrameLayout) {
        val options = DisplayMode.entries
        AlertDialog.Builder(this).setTitle("下次连接生效 · 中控 ${root.width}×${root.height}")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), displayMode.ordinal) { dialog, index ->
                displayMode = options[index]
                preferences.edit().putString("mode", displayMode.name).apply()
                this@Cs11Activity.options.save(SHAPE, SHAPE.initial)
                this@Cs11Activity.options.save(SCALE, SCALE.initial)
                this@Cs11Activity.options.save(FPS, FPS.initial)
                quality.text = "中控画质 · ${displayMode.label}"
                fitScreen(root)
                message(when {
                    displayMode.width > DisplayMode.HD.width -> getString(R.string.quality_high_hint)
                    displayMode == DisplayMode.HD -> getString(R.string.quality_hd_hint)
                    else -> "下次连接生效。60 帧为请求上限，卡顿或黑屏请改回 800×480 · 30 帧。"
                })
                dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    private fun showNavigationPreview(gap: Int) {
        val colors = NavigationColors.detect()
        val sample = requireNotNull(ClusterGuidance.from(
            LegacyGuidance(BydAppleManeuver(350, 30, 0, "中山大道", 1380, 12800), remainingAtMillis = 0),
            now = 0, zone = java.util.TimeZone.getTimeZone("GMT+08:00")))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(gap, gap / 2, gap, gap / 2)
            setBackgroundColor(this@Cs11Activity.backgroundColor)
            addView(label(18f).apply {
                setTextColor(accentColor)
                text = getString(R.string.nav_sample_distance, sample.meters)
            })
            addView(label(22f).apply { text = sample.label })
            addView(label(16f).apply {
                text = getString(R.string.nav_sample_details, requireNotNull(sample.remainingMeters) / 1000.0,
                    requireNotNull(sample.seconds) / 60)
            })
            addView(label(15f).apply {
                setPadding(0, gap / 2, 0, 0)
                text = when {
                    colors == null -> getString(R.string.nav_color_missing)
                    colors.candidates.isEmpty() -> getString(R.string.nav_color_stock)
                    else -> getString(R.string.nav_color_methods, colors.candidates.joinToString("、"))
                }
                if (colors?.bitmapArrow == true) append("\n" + getString(R.string.nav_color_bitmap))
            })
        }
        AlertDialog.Builder(this).setTitle(R.string.nav_sample_title)
            .setView(ScrollView(this).apply { addView(panel) })
            .setPositiveButton(R.string.nav_close, null).show()
    }

    private fun chooseCluster() {
        val navigation = hasNavigationAdapter()
        val music = Build.VERSION.SDK_INT == 19
        val selected = booleanArrayOf(navigationEnabled, musicEnabled)
        val labels = arrayOf(if (navigation) "导航 · 已发现亿咖通接口" else "导航 · 未发现 CS11 接口",
            if (music) "音乐 · 系统媒体与常驻通知" else "音乐 · 需要 Android 4.4")
        val dialog = AlertDialog.Builder(this).setTitle("下次连接生效 · 需实车核对")
            .setMultiChoiceItems(labels, selected) { whichDialog, index, checked ->
                val allowed = if (index == 0) navigation else music
                selected[index] = checked && allowed
                if (!allowed) (whichDialog as AlertDialog).listView.setItemChecked(index, false)
            }.setPositiveButton("保存") { _, _ ->
                preferences.edit().putBoolean("navigation", selected[0]).putBoolean("music", selected[1]).apply()
                message("下次连接 · 导航${if (navigationEnabled) "开启" else "关闭"} · 音乐${if (musicEnabled) "开启" else "关闭"}")
            }.setNegativeButton("取消", null)
            .apply { if (music) setNeutralButton("测试曲名", null) }
            .create()
        dialog.show()
        if (music) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            testTrack(dialog)
        }
    }

    private fun testTrack(dialog: AlertDialog) {
        val button = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        button.isEnabled = false
        var output: MusicOutput? = null
        val focus = AudioManager.OnAudioFocusChangeListener { }
        val finish = Runnable {
            if (diagnostics === dialog) {
                diagnostics = null
                output?.close()
                runCatching { audio.abandonAudioFocus(focus) }
                updateWheel()
                button.isEnabled = true
                dialog.setTitle("下次连接生效 · 需实车核对")
            }
        }
        diagnostics = dialog
        dialog.setOnDismissListener {
            button.removeCallbacks(finish)
            finish.run()
        }
        updateWheel()
        runCatching {
            audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            output = MusicOutput(applicationContext, audio)
            output?.send(Track("HuaPlay 测试", "CS11", "", true))
            dialog.setTitle("请查看仪表曲名 · 10 秒后清除")
            button.postDelayed(finish, 10_000)
        }.onFailure {
            finish.run()
            dialog.setTitle("媒体接口不可用")
        }
    }

    private fun label(size: Float) = TextView(this).apply {
        textSize = size
        setTextColor(if (lightTheme) Color.rgb(16, 26, 38) else Color.WHITE)
        setLineSpacing(0f, 1.2f)
    }

    override fun onResume() {
        super.onResume()
        systemBars()
        if (menu.visibility == View.VISIBLE && !returning) refresh()
        returning = false
        foreground = true
        insertion.reset()
        handler.removeCallbacks(watchUsb)
        if (options.enabled(RECONNECT)) handler.postDelayed(watchUsb, 2000)
        Cs11Session.current?.attach(this)
        if (!busy && menu.visibility == View.GONE) {
            disconnected(getString(R.string.settings_exit), lastStage, lastFrames)
        }
        val wake = sleepingLink
        sleepingLink = null
        if (busy) night.resume(systemNight)
        else if (wake != null && wake.slept(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis()) &&
            wake.usb == trusted.lastUsb) retryLostLink(wake.usb, startup = true)
        updateCounter()
        updateWheel()
    }

    private fun updateWheel() {
        val enabled = foreground && (diagnostics != null || controller?.activeAirPlaySession() != null)
        if (!enabled) wheel.clear()
        val active = controller?.takeIf { foreground && it.activeAirPlaySession() != null }
        if (active == null) {
            cluster?.let {
                it.close()
                clusterReport.text = it.report()
                clusterReport.visibility = View.VISIBLE
            }
            cluster = null
        }
        if (Build.VERSION.SDK_INT < 21) WheelReceiver.listen(this, audio, enabled)
        if (active != null && cluster == null && (navigationEnabled || musicEnabled)) {
            cluster = ClusterLink(applicationContext, audio, active, navigationEnabled, musicEnabled)
        }
    }

    override fun onPause() {
        foreground = false
        insertion.reset()
        handler.removeCallbacks(watchUsb)
        session?.pause(this)
        night.pause()
        updateCounter()
        diagnostics?.dismiss()
        updateWheel()
        super.onPause()
    }

    override fun onStop() {
        cancelAuto()
        session?.let {
            lastStage = it.lastStage
            lastFrames = it.sink?.frameCount() ?: 0
            // Arm only for screen-off teardown, never for Back, background audio or an app switch.
            @Suppress("DEPRECATION")
            val screenOff = (getSystemService(POWER_SERVICE) as? android.os.PowerManager)?.isScreenOn == false
            if (screenOff && !isFinishing && !it.canLeave && it.stable && options.enabled(RECONNECT)) {
                sleepingLink = SleepingLink(it.transport == "USB", SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
            }
            it.detach(this)
        }
        super.onStop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = handleWheel(event) || super.dispatchKeyEvent(event)

    internal fun handleWheel(event: KeyEvent, broadcast: Boolean = false): Boolean {
        if (!foreground) return false
        diagnosticKey?.let {
            val code = event.keyCode
            it.text = "按键  ${KeyEvent.keyCodeToString(code)}  ·  $code  ·  扫描码 ${event.scanCode}"
            val candidate = SiriKey.candidate(code, event.scanCode)
            if (event.isCanceled) offerVoiceKey?.invoke(null)
            else if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) offerVoiceKey?.invoke(candidate)
            return candidate != null || code == KeyEvent.KEYCODE_CALL || code == KeyEvent.KEYCODE_ENDCALL ||
                wheelAction(code, null) != null
        }
        val current = controller ?: return false
        if (event.keyCode != KeyEvent.KEYCODE_BACK &&
            CarPlayRemoteKeys.fromExternalController(event, options.enabled(REMOTE)) &&
            CarPlayRemoteKeys.dispatch(event, current)) return true
        return wheel.dispatch(event, current, broadcast)
    }

    private fun checkAudio() {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val meter = label(16f).apply { text = "麦克风测试约 3 秒，仅显示音量，不保存或发送录音。" }
        diagnosticKey = label(16f).apply { text = "停车后按方向盘按键，查看系统送达的键码。" }
        panel.addView(meter)
        panel.addView(diagnosticKey)
        var candidate: SiriKey? = null
        val bind = Button(this).apply {
            setText(R.string.voice_press)
            isEnabled = false
        }
        val reset = Button(this).apply { setText(R.string.voice_reset) }
        val assign = Button(this).apply { setText(R.string.settings_bind) }
        fun showBinding() {
            candidate = null
            assign.isEnabled = false
            bind.isEnabled = false
            val current = wheel.customVoice
            bind.text = if (current == null) getString(R.string.voice_press)
                else getString(R.string.voice_bound, current.code, current.scan)
            reset.visibility = if (current == null) View.GONE else View.VISIBLE
        }
        offerVoiceKey = { key ->
            candidate = key
            assign.isEnabled = key != null
            bind.isEnabled = key != null
            bind.text = if (key == null) getString(R.string.voice_unavailable)
                else getString(R.string.voice_bind, key.code, key.scan)
        }
        bind.setOnClickListener {
            val key = candidate ?: return@setOnClickListener
            wheel.bind(preferences, WheelAction.SIRI, key)
            showBinding()
        }
        reset.setOnClickListener {
            SiriKey.reset(preferences)
            wheel.customVoice = null
            showBinding()
        }
        showBinding()
        panel.addView(bind)
        panel.addView(reset)
        assign.setOnClickListener {
            val key = candidate ?: return@setOnClickListener
            val labels = getString(R.string.settings_roles).split('/')
            val rows = learnable.mapIndexed { i, action ->
                val current = wheel.assigned(action)
                if (current == null) labels[i] else "${labels[i]} · ${current.code} / ${current.scan}"
            }
            AlertDialog.Builder(this).setTitle(R.string.settings_bind).setItems(rows.toTypedArray()) { _, index ->
                wheel.bind(preferences, learnable[index], key)
                showBinding()
                diagnosticKey?.text = "${labels[index]} · ${key.code} / ${key.scan}"
            }.show()
        }
        panel.addView(assign)
        panel.addView(Button(this).apply {
            setText(R.string.settings_reset_keys)
            setOnClickListener {
                wheel.resetButtons(preferences)
                showBinding()
                diagnosticKey?.setText(R.string.settings_reset_keys)
            }
        })
        var probe: KitKatMicrophone? = null
        var tone: ToneGenerator? = null
        val dialog = AlertDialog.Builder(this).setTitle("声音与按键自检")
            .setView(ScrollView(this).apply { addView(panel) })
            .setPositiveButton("完成", null)
            .setNegativeButton("测麦克风", null)
            .setNeutralButton("播放提示音", null)
            .create()
        dialog.setOnKeyListener { _, _, event -> handleWheel(event) }
        dialog.setOnDismissListener {
            probe?.close()
            tone?.release()
            diagnosticKey = null
            offerVoiceKey = null
            diagnostics = null
            updateWheel()
        }
        diagnostics = dialog
        dialog.show()
        updateWheel()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val played = runCatching {
                val speaker = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 30).also { tone = it }
                speaker.startTone(ToneGenerator.TONE_PROP_BEEP, 300)
            }.getOrDefault(false)
            if (!played) meter.text = "提示音播放失败"
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { button ->
            if (!micAllowed) {
                meter.text = "车机未授予录音权限"
                return@setOnClickListener
            }
            button.isEnabled = false
            meter.text = "请对着车机麦克风说话…"
            val test = KitKatMicrophone { result ->
                runOnUiThread { if (dialog.isShowing) meter.text = result }
            }
            probe = test
            test.checkLevel()
            button.postDelayed({
                test.close()
                if (dialog.isShowing) {
                    if (meter.text.startsWith("请")) meter.text = "录音超时，请检查车机麦克风"
                    button.isEnabled = true
                }
            }, 4500)
        }
    }

    private fun refresh() {
        ready = options.enabled(MFI) || runCatching { store.provisioned() }.getOrDefault(false)
        importButton.visibility = if (ready) View.GONE else View.VISIBLE
        status.text = if (options.enabled(MFI)) "USB CH341" else if (ready) "已找到配件认证文件，连接时校验" else "未配置配件认证，可先自检音频、按键、无线和 USB"

        // System services can be slow at boot. Keep probes off the UI and connection queues.
        if (checkingHardware) return
        checkingHardware = true
        val system = "${Build.MODEL}  ·  Android ${Build.VERSION.RELEASE}  ·  API ${Build.VERSION.SDK_INT}  ·  ${Build.CPU_ABI}"
        info.text = "$system\n${getString(R.string.checking_hardware)}"
        android.os.AsyncTask.THREAD_POOL_EXECUTOR.execute {
            val hardware = hardwareSummary()
            runOnUiThread {
                checkingHardware = false
                if (!isDestroyed) info.text = "$system\n$hardware"
            }
        }
    }

    // The receiver is for API 19/20. Bluetooth permissions there are install-time only.
    @android.annotation.SuppressLint("MissingPermission")
    private fun hardwareSummary(): String {
        val bluetooth = runCatching {
            val bt = adapter
            when {
                bt == null -> "系统不可用"
                !bt.isEnabled -> "未开启"
                else -> "已配对 ${bt.bondedDevices.size} 台设备"
            }
        }.getOrDefault("不可访问")
        val apple = runCatching {
            usb?.deviceList?.values?.count { it.vendorId == 0x05ac }
        }.getOrNull()
        val decoder = runCatching {
            (0 until MediaCodecList.getCodecCount()).asSequence().map(MediaCodecList::getCodecInfoAt)
                .firstOrNull { !it.isEncoder && "video/avc" in it.supportedTypes }?.name
        }.getOrNull()
        return listOf(
            "系统蓝牙  $bluetooth     Wi-Fi  ${if (ssid == null) "未连接或不可读" else "已连接"}",
            "USB  ${if (apple == null) "不可用" else "发现 $apple 台 Apple 设备"}     H.264  ${decoder ?: "未找到解码器"}",
        ).joinToString("\n")
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun wireless() {
        val link = options.number(LINK)
        val name = when (link) {
            1 -> trusted.network.orEmpty()
            2, AUTO_HOTSPOT -> ""
            else -> ssid ?: return message("请先让车机连接 Wi-Fi")
        }
        val phones = adapter?.bondedDevices.orEmpty().toList()
        if (phones.isEmpty()) return message("系统没有可见的配对设备，请先在安卓蓝牙中配对 iPhone")

        AlertDialog.Builder(this).setTitle("选择已配对的 iPhone")
            .setItems(phones.map { it.name ?: it.address }.toTypedArray()) { _, index ->
                val selected = phones[index]
                if (!ready) {
                    AlertDialog.Builder(this).setTitle("测试蓝牙数据通道")
                        .setMessage("将尝试连接所选设备的 iAP2 服务，随后立即断开。无需 Wi-Fi 密码。")
                        .setPositiveButton("测试") { _, _ -> probeBluetooth(selected) }
                        .setNegativeButton("取消", null).show()
                    return@setItems
                }
                if (link == 2 || link == AUTO_HOTSPOT) {
                    start(selected.address)
                    return@setItems
                }
                val password = EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    isSaveEnabled = false
                    hint = "WPA2 密码"
                }
                val network = EditText(this).apply {
                    hint = getString(R.string.settings_hotspot)
                    setText(name)
                    isSingleLine = true
                }
                val remember = CheckBox(this).apply { setText(R.string.settings_remember) }
                val fields = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    if (link == 1) addView(network)
                    addView(password)
                    addView(remember)
                }
                AlertDialog.Builder(this).setTitle(if (link == 1) getString(R.string.settings_hotspot) else name)
                    .setView(ScrollView(this).apply { addView(fields) })
                    .setPositiveButton("连接") { _, _ ->
                        val key = password.text.toString()
                        password.text.clear()
                        val wifi = network.text.toString()
                        if (key.length in 8..63 && wifi.isNotBlank() && wifi.toByteArray().size <= 32)
                            start(selected.address, wifi, key, remember.isChecked)
                        else message(getString(R.string.settings_bad))
                    }.setNegativeButton("取消", null).show()
            }.show()
    }

    /** Check the same service used for wireless bootstrap, without sending identification data. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun probeBluetooth(device: BluetoothDevice) {
        if (probe != null) return
        val socket = runCatching {
            device.createRfcommSocketToServiceRecord(UUID.fromString("00000000-deca-fade-deca-deafdecacafe"))
        }.getOrNull() ?: return message("车机不允许创建蓝牙数据通道")
        probe = socket
        message("正在测试蓝牙 iAP2 通道…")
        status.postDelayed({
            if (probe === socket) {
                probe = null
                runCatching { socket.close() }
                message("蓝牙 iAP2 超时，请检查系统蓝牙配对")
            }
        }, 12_000)
        worker.execute {
            val connected = runCatching { socket.connect() }.isSuccess
            runCatching { socket.close() }
            runOnUiThread {
                if (probe === socket) {
                    probe = null
                    message(if (connected) "蓝牙 iAP2 通道可连接，尚未验证配件认证和投屏"
                        else "无法连接蓝牙 iAP2 服务，请确认选择的是 iPhone 并已配对")
                }
            }
        }
    }

    private fun wired() {
        val manager = usb ?: return message("系统未提供 USB Host 服务")
        val host = IphoneUsbHost(this, manager, IphoneUsbMatcher.appleVendor())
        val phone = host.discover().firstOrNull() ?: return message("未发现 Apple 设备，请检查数据线和 USB 数据口")
        if (!ready) {
            receiver?.close()
            receiver = host.registerPermissionReceiver {
                if (it is IphoneUsbHost.PermissionResult.Granted) inspect(manager, it.device)
                else message("USB 授权被拒绝")
            }
            if (host.requestPermission(phone) is IphoneUsbHost.PermissionRequest.AlreadyGranted) inspect(manager, phone)
            return
        }
        if (Build.VERSION.SDK_INT < 21) {
            AlertDialog.Builder(this).setTitle(R.string.usb_local_title)
                .setMessage(R.string.usb_local_message)
                .setPositiveButton(android.R.string.ok) { _, _ -> start() }
                .setNegativeButton(android.R.string.cancel, null).show()
            return
        }
        AlertDialog.Builder(this).setTitle("允许 USB 本地隧道？")
            .setMessage(R.string.usb_vpn_message)
            .setPositiveButton("继续") { _, _ ->
                runCatching {
                    val request = VpnService.prepare(this)
                    when {
                        request == null -> start()
                        // Some KitKat head units return an explicit Intent for a missing system app.
                        packageManager.resolveActivity(request, 0) == null -> message(getString(R.string.usb_vpn_missing))
                        else -> startActivityForResult(request, VPN)
                    }
                }.onFailure { message(getString(R.string.usb_vpn_missing)) }
            }.setNegativeButton("取消", null).show()
    }

    private fun inspect(manager: UsbManager, device: UsbDevice) {
        worker.execute {
            val result = runCatching {
                val configs = device.configurations(manager)
                val mux = configs.any { IphoneCarPlayConfiguration.usbMuxInterface(it) != null }
                val ncm = configs.any { NcmFunctionDiscovery.find(it) != null }
                "USB 已授权，读到 ${configs.size} 个配置，USBMUX ${if (mux) "有" else "无"}，NCM ${if (ncm) "有" else "无"}。未切换模式"
            }.getOrDefault("无法读取 USB 描述符")
            runOnUiThread { message(result) }
        }
    }

    private var returning = false

    private fun pick(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
        try {
            startActivityForResult(intent, request)
        } catch (_: android.content.ActivityNotFoundException) {
            certificate = null
            message("车机没有系统文件选择器，请使用预配置认证的构建")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        returning = true
        if (requestCode == VPN) {
            if (resultCode == RESULT_OK) start() else message("未授权 VPN，已取消 USB 连接")
            return
        }
        val uri = data?.data
        val previous = certificate
        certificate = null
        if (resultCode != RESULT_OK || uri?.scheme != "content") return
        when (requestCode) {
            ICON, IMPORT, EXPORT, REPORT -> fileResult(requestCode, uri)
            CERTIFICATE -> {
                certificate = uri
                AlertDialog.Builder(this).setTitle("请选择私钥 identity.pk8")
                    .setPositiveButton("选择私钥") { _, _ -> pick(PRIVATE_KEY) }
                    .setNegativeButton("取消") { _, _ -> certificate = null }.show()
            }
            PRIVATE_KEY -> {
                if (previous == null) return message("请重新选择证书")
                importButton.isEnabled = false
                message("正在验证配件证书和私钥…")
                worker.execute {
                    val result = runCatching {
                        store.install { name ->
                            val source = if (name == "identity.pk8") uri else previous
                            requireNotNull(contentResolver.openInputStream(source))
                        }
                    }
                    runOnUiThread {
                        if (!isDestroyed) {
                            importButton.isEnabled = true
                            refresh()
                            message(if (result.isSuccess) "证书与私钥匹配，可尝试连接"
                                else "未导入。请检查文件格式、密钥配对及车机加密支持")
                        }
                    }
                }
            }
        }
    }

    private fun message(text: String) { status.text = text }

    private fun start(phone: String? = null, network: String = "", passphrase: String = "", remember: Boolean = false, retry: Boolean = false) {
        cancelAuto()
        Cs11Session.start(this, displayMode, phone, network, passphrase, remember, retry)
    }

    internal val visible get() = foreground

    internal fun showProjection(session: Cs11Session) {
        sleepingLink = null
        cancelAuto()
        systemBars()
        wheel.doubleMillis = options.number(SIRI_DOUBLE)
        wheel.setHold(options.number(SIRI_HOLD))
        configureNight()
        if (foreground) night.resume(systemNight)
        lastTransport = session.transport
        lastFrames = 0
        menu.visibility = View.GONE
        fitScreen(screen.parent as FrameLayout)
        showProgress(session.status)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        mediaReady()
        linkChanged()
    }

    internal fun mediaReady() {
        attachSurface(surface)
        updateCounter()
    }

    internal fun linkChanged() {
        updateCorners()
        if (foreground) sendNight(night.night)
        updateWheel()
    }

    internal fun showProgress(value: String) { progress.text = value }

    private fun stop(reason: String) { session?.end(reason) }

    internal fun disconnected(reason: String, stage: String, frames: Long) {
        insertion.reset()
        handler.removeCallbacks(counter)
        fps.text = ""
        night.pause()
        lastFrames = frames
        maskRevision++
        corners.setIphoneMask(null)
        lastStage = stage
        progress.text = ""
        wheel.clear()
        updateWheel()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        menu.visibility = View.VISIBLE
        message(reason)
        if (reason.isNotEmpty() && foreground && !isFinishing && lightTheme != wantsLightTheme()) recreate()
    }

    // Android 4.4 uses the hardware Back callback.
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        if (menu.visibility == View.GONE) stop("已断开") else super.onBackPressed()
    }

    override fun onDestroy() {
        session?.detach(this)
        handler.removeCallbacksAndMessages(null)
        maskRevision++
        corners.setIphoneMask(null)
        picture?.close()
        if (screen is TextureView) surface?.release()
        surface = null
        receiver?.close()
        runCatching { probe?.close() }
        probe = null
        worker.shutdown()
        super.onDestroy()
    }

    internal companion object {
        val busy get() = Cs11Session.current != null
        private const val SWIPE_DP = 48
        const val CONTROL_HEIGHT_DP = 48
        const val VPN = 1
        const val CERTIFICATE = 2
        const val PRIVATE_KEY = 3
    }
}
