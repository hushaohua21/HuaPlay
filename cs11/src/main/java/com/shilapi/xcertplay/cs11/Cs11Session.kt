@file:Suppress("DEPRECATION")
package com.shilapi.xcertplay.cs11

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.media.AudioManager
import android.media.MediaCodecList
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.shilapi.xcertplay.cs11.ConnectionHealth.Event
import android.widget.Toast
import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.cs11.Option.*
import com.shilapi.xcertplay.location.AndroidCarPlayLocationProvider
import com.shilapi.xcertplay.orchestration.*
import com.shilapi.xcertplay.transport.*
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Main-thread owner. Transport callbacks capture this session, never a particular Activity. */
internal class Cs11Session private constructor(private val app: Context, val transport: String,
    val canvas: AirPlayDisplayConfig) {
    private val options = Options(app)
    private val store = ReceiverStore(app)
    private val trusted = TrustedPhone(app)
    @Volatile private var cancelled = false
    private var hotspot: CarHotspot? = null // worker-owned
    private var connectedAt: Long? = null
    private var retryAttempt = false
    private var canRetryStart = false
    private val history = ConnectionHealth(SystemClock::elapsedRealtime)
    private val startupLimit = Runnable {
        if (current === this && connectedAt == null && controller?.activeAirPlaySession() == null) {
            history.mark(Event.TIMEOUT)
            lost("连接超时 · $lastStage，请检查手机和连接方式。", transient = true)
        }
    }
    private val endedLimit = Runnable {
        if (current === this && controller?.activeAirPlaySession() == null) end("会话已结束")
    }

    private fun armStartupLimit() {
        handler.removeCallbacks(startupLimit)
        if (connectedAt == null) history.timeoutMillis()?.let { handler.postDelayed(startupLimit, it) }
    }

    private fun requestFrame() {
        val active = controller?.activeAirPlaySession() ?: return
        history.mark(Event.REQUEST_FRAME)
        worker.execute { if (!active.isClosed) active.sendCommand(mapOf("type" to "forceKeyFrame")) }
    }

    private var awaitingTexture = false

    fun textureUpdated() {
        sink?.textureUpdated()
        if (awaitingTexture) {
            awaitingTexture = false
            status = ""
            screen?.showProgress(status)
        }
    }

    private val firstPicture = object : Runnable {
        var requested = false
        override fun run() {
            val output = sink ?: return
            if (current !== this@Cs11Session || screen?.visible != true || controller?.activeAirPlaySession() == null ||
                !output.needsPicture()) return
            if (!requested) {
                requested = true
                requestFrame()
                handler.postDelayed(this, 6000)
            } else {
                history.mark(Event.NO_FRAME)
                awaitingTexture = true
                status = "已连接，尚未收到画面。请检查手机上的 CarPlay 提示。"
                screen?.showProgress(status)
            }
        }
    }

    private fun watchPicture() {
        handler.removeCallbacks(firstPicture)
        firstPicture.requested = false
        handler.postDelayed(firstPicture, 4000)
    }

    fun diagnostic() = history.summary() + "\n" + sink?.statistics().orEmpty()

    private val receiverName = app.getString(R.string.receiver_name)
    private val grace = options.number(GRACE)
    private val lease = BackgroundLease { end() }
    private var registration: SessionService.Registration? = null
    private val handler = Handler(Looper.getMainLooper())
    var screen: Cs11Activity? = null
        private set
    var controller: CarPlayController? = null
        private set
    var sink: KitKatMedia? = null
        private set
    var lastStage = "Preparing"
        private set
    var status = "正在验证配件身份…"
        private set
    val canLeave get() = registration != null
    val stable get() = connectedAt?.let { SystemClock.elapsedRealtime() - it >= 5000 } == true &&
        controller?.activeAirPlaySession() != null

    fun linkActive() {
        if (current !== this) return
        handler.removeCallbacks(startupLimit)
        NavigationWidgetUpdater.attachIfPlaced(app)
        if (grace != 0 && registration == null) {
            registration = SessionService.start(app) { end() }
            if (registration == null) notice(app.getString(R.string.settings_no_service))
        }
        screen?.linkChanged()
    }

    private fun releaseService() {
        registration?.let { SessionService.release(app, it) }
        registration = null
    }

    fun attach(activity: Cs11Activity) {
        if (current !== this || !lease.resume()) return
        val returning = screen !== activity
        screen = activity
        sink?.foreground(activity.visible)
        if (returning) activity.showProjection(this)
        if (connectedAt != null) watchPicture()
    }

    fun pause(activity: Cs11Activity) {
        if (screen !== activity) return
        sink?.foreground(false)
    }

    fun detach(activity: Cs11Activity) {
        if (screen !== activity) return
        if (!canLeave) return end(app.getString(R.string.settings_exit))
        pause(activity)
        screen = null
        sink?.attach(null)
        lease.leave(grace)
    }

    private fun update(block: () -> Unit) {
        handler.post { if (current === this) block() }
    }

    private fun notice(message: String) = update {
        if (screen != null) Toast.makeText(app, message, Toast.LENGTH_LONG).show()
    }

    private fun fail(reason: String, event: Event) = update {
        history.mark(event)
        end(reason)
    }

    private fun connect(mode: DisplayMode, phone: String?, network: String, passphrase: String, remember: Boolean) {
        val link = options.number(LINK)
        val bridge = options.enabled(MFI)
        history.mark(if (retryAttempt) Event.RETRY else Event.PREPARING)
        canRetryStart = if (phone == null) trusted.lastUsb else
            trusted.address == phone && trusted.used(link) && when (link) {
                AUTO_HOTSPOT -> network.isNotBlank() && network == trusted.network
                2 -> true
                else -> network == trusted.network && trusted.password(phone, network, link) == passphrase
            }
        armStartupLimit()
        worker.execute {
            runCatching {
                if (android.os.Build.VERSION.SDK_INT < 21 && AirPlayCrypto.chachaProvider == null) {
                    AirPlayCrypto.chachaProvider = runCatching { org.conscrypt.Conscrypt.newProvider() }.getOrNull()
                }
                if (!bridge) store.prepare()
                val gps = if (options.enabled(GPS)) runCatching { AndroidCarPlayLocationProvider(app) }.getOrNull() else null
                val identity = store.identity()
                val ap = if (phone != null && link == AUTO_HOTSPOT) {
                    runCatching {
                        update { history.mark(Event.HOTSPOT) }
                        CarHotspot.create(app).also { hotspot = it }.prepare(network.ifBlank { null }) { cancelled }
                    }.getOrElse {
                        fail(app.getString(R.string.settings_hotspot_failed), Event.HOTSPOT_UNAVAILABLE)
                        return@execute
                    }
                } else null
                val pairings = store.pairings()
                val mac = MessageDigest.getInstance("SHA-256").digest(identity.publicKey).copyOf(6)
                mac[0] = ((mac[0].toInt() and 252) or 2).toByte()
                val id = mac.joinToString(":") { "%02X".format(it.toInt() and 255) }
                @android.annotation.SuppressLint("MissingPermission")
                val bt = runCatching { BluetoothAdapter.getDefaultAdapter()?.address }.getOrNull() ?: id
                val serial = id.replace(":", "")
                val config = CarPlayRuntimeConfig(
                    mfiTarget = if (bridge) MfiTarget.USB_CH341 else MfiTarget.LOCAL,
                    ch341Devices = if (bridge) listOf(UsbDeviceId(0x1a86, 0x5512)) else emptyList(),
                    availableCurrentMilliAmps = options.number(CURRENT),
                    locationReportingEnabled = gps != null,
                    hostMac = mac, label = receiverName, hostName = "huaplay-$serial",
                    // Keep the accessory serial stable across upgrades from the first CS11 build.
                    identification = Iap2IdentificationConfig(receiverName, options[MODEL], options[MAKER],
                        "DIPLAY-$serial", "0.9", "1.0", 3, locationInformationEnabled = gps != null),
                    transport = if (phone == null) CarPlayTransport.WIRED else CarPlayTransport.WIRELESS,
                    wirelessBluetoothDeviceAddress = phone,
                    wirelessHotspotMode = when (link) {
                        1, AUTO_HOTSPOT -> WirelessHotspotMode.MANUAL
                        2 -> WirelessHotspotMode.WIFI_P2P
                        else -> WirelessHotspotMode.EXISTING_WIFI
                    },
                    wifiP2pPreferredChannel = options.number(CHANNEL),
                    manualHotspotSsid = ap?.name ?: network, manualHotspotPassphrase = ap?.key ?: passphrase,
                    existingWifiSsid = network, existingWifiPassphrase = passphrase,
                )
                val hevc = options.enabled(HEVC) && runCatching {
                    (0 until MediaCodecList.getCodecCount()).map(MediaCodecList::getCodecInfoAt)
                        .any { !it.isEncoder && "video/hevc" in it.supportedTypes }
                }.getOrDefault(false)
                val micAllowed = app.checkCallingOrSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                val base = cs11Config(receiverName, id, bt, micAllowed && options.enabled(MIC), mode)
                val airplay = options.offer(base, mode, VehicleIcon(app).load(), phone != null, hevc, canvas)
                update {
                    runCatching {
                        if (options.enabled(HEVC) && !hevc) notice("HEVC → H.264")
                        if (options.enabled(MIC) && !airplay.microphone) notice("未授予录音权限，通话和 Siri 无法使用车机麦克风")
                        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        val output = KitKatMedia(null, airplay.main, options, phone != null, audio, ::notice,
                            { fail(it, Event.MEDIA_ERROR) }) { update { requestFrame() } }
                        output.foreground(screen?.visible == true)
                        sink = output
                        screen?.mediaReady()
                        controller = CarPlayController(app, config, airplay, identity, pairings,
                            object : AirPlaySessionListener {
                                override val wantsTrace = false
                                override fun onCornerMask(session: AirPlaySession, png: ByteArray, displayWidth: Int) =
                                    update { screen?.updateCorners() }

                                override fun onSessionActive(session: AirPlaySession) = update {
                                    if (controller?.activeAirPlaySession() !== session) return@update
                                    handler.removeCallbacks(startupLimit)
                                    handler.removeCallbacks(endedLimit)
                                    connectedAt = SystemClock.elapsedRealtime()
                                    history.mark(Event.ACTIVE)
                                    watchPicture()
                                    trusted.connected(phone, ap?.name ?: network, link, passphrase.takeIf { remember && ap == null })
                                    linkActive()
                                }
                                override fun onSessionEnded(session: AirPlaySession) = update {
                                    if (controller?.activeAirPlaySession() == null) {
                                        output.stopAudio()
                                        releaseService()
                                        history.mark(Event.SESSION_ENDED)
                                        handler.removeCallbacks(firstPicture)
                                        handler.removeCallbacks(endedLimit)
                                        if (screen == null) end() else handler.postDelayed(endedLimit, 10_000)
                                    }
                                    screen?.linkChanged()
                                }
                                override fun onVideoFrameRendered(session: AirPlaySession) = update {
                                    if (controller?.activeAirPlaySession() !== session) return@update
                                    history.mark(Event.FIRST_FRAME)
                                    awaitingTexture = false
                                    status = ""
                                    screen?.showProgress(status)
                                }
                                // The controller opens the car launcher. onStop applies the driver's background policy.
                                override fun onTransportError(message: String) = update {
                                    history.mark(Event.TRANSPORT_ERROR)
                                    lost(message)
                                }
                            }, CarPlayMediaEngine(output, microphoneEnabled = airplay.microphone),
                            { state -> update { report(state) } },
                            { store.load(it) }, { store.load() }, store::save, store::clear, locationProvider = gps)
                        controller!!.start()
                    }.onFailure { history.mark(Event.SETUP_ERROR); end("启动失败 · ${it.javaClass.simpleName}") }
                }
            }.onFailure { fail("认证或连接配置无效 · ${it.javaClass.simpleName}", Event.SETUP_ERROR) }
        }
    }

    private fun lost(reason: String, transient: Boolean = false) {
        val activity = screen
        val activeFor = connectedAt?.let { SystemClock.elapsedRealtime() - it }
        end(reason)
        val retryStart = activeFor == null && transient && !retryAttempt && canRetryStart
        if (retryStart || (activeFor != null && activeFor >= 5000)) {
            activity?.retryLostLink(transport == "USB", startup = retryStart)
        }
    }

    internal fun report(state: CarPlayStatus) {
        if (current !== this) return
        history.stage(state)
        if (state is CarPlayStatus.Failed) return lost(history.explain(state), history.retryable(state))
        lastStage = state.javaClass.simpleName
        armStartupLimit()
        if (transport == "USB") android.util.Log.i("HuaPlayUSB", "Stage $lastStage")
        status = when (state) {
            CarPlayStatus.Pairing -> "请解锁 iPhone 并确认信任"
            CarPlayStatus.RequestingIphonePermission -> "请允许访问 USB"
            CarPlayStatus.ControlEnded -> return end("连接已结束")
            else -> if (status.isEmpty()) "" else "正在连接 · $lastStage"
        }
        screen?.showProgress(status)
    }

    fun end(reason: String = app.getString(R.string.settings_exit)) {
        if (current !== this) return
        current = null
        cancelled = true
        handler.removeCallbacksAndMessages(null)
        history.mark(Event.CLOSED)
        previousReport = diagnostic()
        lease.cancel()
        releaseService()
        val old = controller
        val media = sink
        controller = null
        sink = null
        media?.attach(null)
        media?.stopCapture()
        val frames = media?.frameCount() ?: 0
        worker.execute {
            try {
                old?.close()
                old?.awaitClosed(3000)
            } finally {
                hotspot?.close()
                media?.close()
            }
        }
        screen?.disconnected(reason, lastStage, frames)
        screen = null
    }

    companion object {
        // Queue a new connection behind the previous USB teardown.
        private val worker = Executors.newSingleThreadExecutor()
        var previousReport = ""
            private set
        var current: Cs11Session? = null
            private set

        fun begin(activity: Cs11Activity, transport: String): Cs11Session? {
            if (current != null) return null
            val session = Cs11Session(activity.applicationContext, transport, activity.projectionCanvas())
            current = session
            session.attach(activity)
            return session
        }

        fun start(activity: Cs11Activity, mode: DisplayMode, phone: String?, network: String,
            passphrase: String, remember: Boolean, retry: Boolean) {
            begin(activity, if (phone == null) "USB" else "Wi-Fi")?.apply {
                retryAttempt = retry
                connect(mode, phone, network, passphrase, remember)
            }
        }
    }
}
