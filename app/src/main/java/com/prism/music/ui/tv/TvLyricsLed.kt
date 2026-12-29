package com.prism.music.ui.tv

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import com.prism.music.playback.DasTiming
import kotlin.math.roundToInt

internal enum class TvLedState { OFF, CONNECTING, LINKED, UNAVAILABLE }

/** Listening Room's wire format. Only the newest sample is retained between 83 ms LED ticks. */
internal class TvLedFrames {
    var rgb = 0
        private set
    var pulse = 0
        private set
    private var pending = false
    private var next = 0L

    fun offer(color: Int, strength: Float) {
        rgb = color and 0xffffff
        pulse = if (strength.isFinite()) (1000f * strength.coerceIn(0f, 1f)).roundToInt() else 0
        pending = true
    }

    fun delayMs(now: Long) = if (pending) (next - now).coerceAtLeast(0L) else -1L

    fun sent(now: Long) {
        pending = false
        next = now + 83L
    }
}

private const val FRAME = 1
private const val STOP = 2
private const val STATUS = 3

internal fun tvLedReply(current: Boolean, owner: Int, sender: Int, what: Int, value: Int): TvLedState? {
    if (!current || owner < 0 || owner != sender || what != STATUS) return null
    return when (value) {
        1 -> TvLedState.LINKED
        0 -> TvLedState.CONNECTING
        -1 -> TvLedState.UNAVAILABLE
        else -> null
    }
}

/** Main-thread client scoped to the visible TV lyrics screen. DAS TV owns the LED Studio handoff. */
internal class TvLyricsLed(context: Context, private val status: (TvLedState) -> Unit) {
    private val app = context.applicationContext
    private val target = ComponentName(DasTiming.ROOM, DasTiming.ROOM + ".PrismLightingService")
    private val main = Handler(Looper.getMainLooper())
    private var state = TvLedState.OFF
    private var connection: Binding? = null
    private var retried = false
    private val retry = Runnable { connect() }

    fun start() {
        if (state != TvLedState.OFF) return
        retried = false
        connect()
    }

    fun frame(rgb: Int, strength: Float) {
        val current = connection ?: return
        current.frames.offer(rgb, strength)
        current.schedule()
    }

    fun stop() {
        main.removeCallbacks(retry)
        release()
        publish(TvLedState.OFF)
    }

    private fun publish(value: TvLedState) {
        if (state == value) return
        state = value
        status(value)
    }

    private fun trustedUid(): Int? {
        if (app.packageName != DasTiming.DEV) return null
        val pm = app.packageManager
        return try {
            val uid = pm.getPackageUid(DasTiming.ROOM, 0)
            uid.takeIf { it >= 0 && pm.getPackagesForUid(it)?.singleOrNull() == DasTiming.ROOM && DasTiming.roomSigned(pm) }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun connect() {
        val uid = trustedUid() ?: return publish(TvLedState.UNAVAILABLE)
        val next = Binding(uid)
        connection = next
        val bound = try {
            app.bindService(Intent().setComponent(target), next, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
        if (!bound) return fail()
        main.postDelayed(next.timeout, 4000L)
        publish(TvLedState.CONNECTING)
    }

    private fun fail() {
        release()
        publish(TvLedState.UNAVAILABLE)
    }

    private fun release() {
        val old = connection ?: return
        connection = null
        main.removeCallbacks(old.timeout)
        main.removeCallbacks(old.send)
        old.remote?.let {
            try {
                it.send(Message.obtain(null, STOP).apply { replyTo = old.reply })
            } catch (_: RemoteException) { /* Peer already gone. */ }
        }
        try {
            app.unbindService(old)
        } catch (_: IllegalArgumentException) { /* Binding never established. */ }
    }

    private inner class Binding(private val owner: Int) : ServiceConnection {
        val frames = TvLedFrames()
        var remote: Messenger? = null
        private var scheduled = false
        val timeout = Runnable { disconnected() }

        // A new reply binder doubles as the session token. Late replies cannot affect a later song.
        val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
            val value = tvLedReply(connection === this, owner, message.sendingUid, message.what, message.arg1)
            if (value != null) {
                main.removeCallbacks(timeout)
                if (value == TvLedState.UNAVAILABLE) fail() else publish(value)
            }
            true
        })

        fun schedule() {
            if (scheduled || remote == null) return
            val delay = frames.delayMs(SystemClock.uptimeMillis())
            if (delay < 0L) return
            scheduled = true
            main.postDelayed(send, delay)
        }

        val send = Runnable {
            scheduled = false
            if (connection !== this) return@Runnable
            val peer = remote ?: return@Runnable
            try {
                peer.send(Message.obtain(null, FRAME, frames.rgb, frames.pulse).apply { replyTo = reply })
                frames.sent(SystemClock.uptimeMillis())
            } catch (_: RemoteException) {
                disconnected()
            }
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (connection !== this) return
            if (name != target || trustedUid() != owner) return fail()
            remote = Messenger(service)
            schedule()
        }

        override fun onServiceDisconnected(name: ComponentName) = disconnected()
        override fun onBindingDied(name: ComponentName) = disconnected()
        override fun onNullBinding(name: ComponentName) {
            if (connection === this) fail()
        }

        private fun disconnected() {
            if (connection !== this) return
            if (retried) return fail()
            retried = true
            release()
            main.postDelayed(retry, 1000L)
            publish(TvLedState.CONNECTING)
        }
    }
}
