package com.shilapi.xcertplay.cs11

import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.ConnectionFailureCause
import com.shilapi.xcertplay.orchestration.StartupIssue
import java.util.ArrayDeque

/** No raw status payloads, SSIDs, phone identifiers, exception messages or packet contents. */
internal class ConnectionHealth(private val now: () -> Long) {
    private val start = now()
    private val steps = ArrayDeque<String>()
    private var previous = ""
    private var lastStage: CarPlayStatus? = null

    enum class Event {
        PREPARING, RETRY, HOTSPOT, HOTSPOT_UNAVAILABLE, ACTIVE, FIRST_FRAME, REQUEST_FRAME,
        NO_FRAME, SESSION_ENDED, TRANSPORT_ERROR, MEDIA_ERROR, SETUP_ERROR, TIMEOUT, CLOSED
    }

    fun mark(event: Event) = add(event.name)

    fun stage(state: CarPlayStatus) {
        if (state is CarPlayStatus.Failed) {
            add("Failed/" + (state.issue ?: state.knownCause ?: state.startupFailure ?: "OTHER"))
        } else {
            // HotspotReady includes network identifiers. Never retain them in the report.
            lastStage = if (state is CarPlayStatus.HotspotReady) null else state
            add(state.javaClass.simpleName)
        }
    }

    private fun add(label: String) {
        if (previous == label) return
        previous = label
        if (steps.size == 24) steps.removeFirst()
        steps.addLast("+${now() - start}ms $label")
    }

    fun summary() = steps.joinToString(" → ")

    fun timeoutMillis(): Long? = when (lastStage) {
        // The system and the existing Lockdown client own the user's decision timeout.
        CarPlayStatus.Pairing, CarPlayStatus.WaitingForMfi, CarPlayStatus.RequestingMfiPermission,
        CarPlayStatus.RequestingIphonePermission -> null
        CarPlayStatus.WaitingForIphone, is CarPlayStatus.IphoneNotListed -> 45_000L
        else -> 75_000L // Longer than the controller's wired re-request and first-TCP deadlines.
    }

    fun retryable(failure: CarPlayStatus.Failed): Boolean {
        if (failure.wifiResetRequired || failure.knownCause != null || timeoutMillis() == null) return false
        return failure.issue == StartupIssue.USB_TIMEOUT || failure.startupFailure?.retryable == true
    }

    fun explain(failure: CarPlayStatus.Failed): String = when {
        failure.issue == StartupIssue.MDNS_BIND ->
            "无线发现无法绑定 UDP 5353，请检查旧版投屏是否仍在运行，退出后重试。"
        failure.knownCause == ConnectionFailureCause.CHOSEN_IPHONE_NOT_PAIRED ->
            "所选 iPhone 已取消配对，请重新配对后再选择。"
        failure.wifiResetRequired -> "车机无线接口未就绪，请检查 Wi-Fi 和热点状态后重试。"
        failure.knownCause == ConnectionFailureCause.CAR_HOTSPOT_DETAILS_DIFFER ->
            "车机热点与保存的配置不一致，请重新选择并核对热点。"
        failure.issue == StartupIssue.USB_TIMEOUT -> "USB 通信超时，请解锁 iPhone 并检查数据线和信任提示。"
        else -> failure.message
    }
}

/** Elapsed time includes deep sleep, uptime excludes it. No wake lock or background polling. */
internal class SleepingLink(val usb: Boolean, private val elapsed: Long, private val uptime: Long) {
    fun slept(now: Long, awake: Long): Boolean =
        now >= elapsed && awake >= uptime && (now - elapsed) - (awake - uptime) >= 5000
}
