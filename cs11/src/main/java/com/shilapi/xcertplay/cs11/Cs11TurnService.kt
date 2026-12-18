package com.shilapi.xcertplay.cs11

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.IInterface
import android.util.Log
import com.shilapi.xcertplay.hud.BydAppleManeuver
import java.io.Closeable

// Turn.setArrow2 uses a different vocabulary from INaviInteraction.updateTurnByTurnArrow.
// The cluster chooses the artwork and tint. Never pass these IDs to the adapter.
internal fun turnServiceArrow(turn: BydAppleManeuver): Int? = when (turn.type) {
    1, 20, 47, 49 -> 7
    2, 21, 48, 50 -> 6
    3, 5 -> 1
    4, 18, 26 -> when (turn.drivingSide) {
        0 -> 2
        1 -> 3
        else -> null
    }
    // HuaPlay labels type 19 as a U-turn. Keep the adapter for that ambiguous case.
    6 -> 15
    7, in 28..46 -> 29
    10, 12, 24, 25, 27 -> 17
    13, 52 -> 11
    14, 53 -> 10
    22 -> 19
    23 -> 12
    else -> null
}

private const val PACKAGE = "com.ecarx.dim_interaction"
private const val BEANS = "$PACKAGE.bussiness.bean."
private const val NAV = "${BEANS}INavigationDI"
private const val ADAPTER = "${BEANS}IAdapterDI"
private const val TAG = "HuaPlayDIM"

/** Only the enabled CS11 navigation path constructs this. Binder callbacks never submit guidance. */
internal class Cs11TurnService(private val app: Context) : ServiceConnection, Closeable {
    @Volatile private var binder: IBinder? = null
    private var sender: TurnSender? = null
    private var active: TurnSender? = null
    private var fallback: DimOutput? = null
    @Volatile private var closed = false
    private val bound = runCatching {
        val request = Intent(app.packageName + ".DIM_NAVIGATION")
            .setClassName(PACKAGE, "$PACKAGE.server.DiServer")
            .putExtra("app_type", "com.ecarx.di_server")
        app.bindService(request, this, Context.BIND_AUTO_CREATE)
    }.getOrDefault(false)

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (!closed) binder = service
    }
    override fun onServiceDisconnected(name: ComponentName) { binder = null }

    // Serialized on the existing instrument worker. Missing totals must not turn into a false zero.
    fun send(frame: ClusterGuidance): Boolean {
        if (closed) return false
        val endpoint = binder
        if (bound && endpoint != null && endpoint.isBinderAlive && frame.serviceArrow != null &&
            frame.remainingMeters != null && frame.seconds != null) {
            val result = runCatching {
                val target = sender?.takeIf { it.binder === endpoint && it.connected() }
                    ?: TurnSender(endpoint).also { sender = it }
                fallback?.clear()
                if (active !== target) {
                    clearService()
                    Log.i(TAG, "CS11 turnByTurn active")
                }
                target.submit(frame)
                active = target
            }
            if (result.isSuccess) return true
            Log.w(TAG, "CS11 turnByTurn unavailable: ${result.exceptionOrNull()?.javaClass?.simpleName}")
            // Wait for a fresh service connection before retrying a failed remote interface.
            if (binder === endpoint) binder = null
            sender = null
        }
        clearService()
        val adapter = fallback ?: DimOutput(app).also {
            fallback = it
            Log.i(TAG, "Using CS11 navigation adapter")
        }
        return adapter.send(frame)
    }

    private fun clearService() {
        val previous = active ?: return
        active = null
        if (previous.connected()) runCatching { previous.stop() }
            .onFailure { Log.w(TAG, "Could not clear CS11 turn") }
    }

    fun arrive() {
        if (active != null) clearService() else fallback?.arrive()
    }

    fun clear() {
        clearService()
        fallback?.clear()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            clear()
        } finally {
            sender = null
            binder = null
            if (bound) app.unbindService(this)
        }
    }
}

/** Resolve all required vendor methods before the first write. No vendor classes in the APK. */
private class TurnSender(val binder: IBinder) {
    private val loader = Class.forName("com.ecarx.xui.adaptapi.diminteraction.DimInteraction").classLoader
    private fun vendor(name: String) = Class.forName(name, false, loader)
    private fun service(name: String) = vendor(name + "\$Stub").getMethod("asInterface", IBinder::class.java)
        .invoke(null, binder)
    private val api = vendor(NAV)
    private val target = when (binder.interfaceDescriptor) {
        NAV -> service(NAV)
        ADAPTER -> vendor(ADAPTER).getMethod("getINavigationDI").invoke(service(ADAPTER))
        else -> error("Unrecognized DIM interface")
    }.also { check(api.isInstance(it)) } as IInterface
    private val turn = vendor(BEANS + "Turn")
    private val constructor = turn.getConstructor()
    private val send = api.getMethod("turnByTurn", turn)
    private val state = turn.getMethod("setTurnState", Integer.TYPE)
    private val arrow = turn.getMethod("setArrow2", Integer.TYPE)
    private val street = turn.getMethod("setStreetName3", String::class.java)
    private val next = turn.getMethod("setDistanceToNextGuidance9", String::class.java)
    private val distance = turn.getMethod("setDistance5", String::class.java)
    private val duration = turn.getMethod("setTimeEstimated7", String::class.java)

    fun connected() = binder.isBinderAlive && target.asBinder().isBinderAlive

    fun submit(frame: ClusterGuidance) {
        check(connected())
        val message = constructor.newInstance()
        state.invoke(message, 1)
        arrow.invoke(message, requireNotNull(frame.serviceArrow))
        street.invoke(message, frame.label)
        next.invoke(message, frame.meters.toString())
        distance.invoke(message, requireNotNull(frame.remainingMeters).toString())
        duration.invoke(message, requireNotNull(frame.seconds).toString())
        send.invoke(target, message)
    }

    fun stop() {
        val message = constructor.newInstance()
        state.invoke(message, 3)
        send.invoke(target, message)
    }
}
