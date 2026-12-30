package dev.sparetext.gateway

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException

const val TAG = "SparetextGateway"

class App : Application() {
    val gateway by lazy { Gateway(this) }
}

/**
 * The gateway itself. One loop talks to the server, one sends texts, and both can be asked to look
 * again at any moment. Everything goes through [Store] first, so nothing is lost when Android stops
 * the app halfway.
 */
class Gateway(private val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store = Store(context)
    val api = Api()

    /** The server could be reached the last time we tried. Null before the first try. */
    val online = MutableStateFlow<Boolean?>(null)
    val wakeConnected = MutableStateFlow(false)

    private val asked = Channel<Unit>(Channel.CONFLATED)
    private val outbox = Channel<Job>(Channel.UNLIMITED)
    private val waiting = ConcurrentHashMap.newKeySet<String>()
    private val oneAtATime = Mutex()
    private var failures = 0

    init {
        scope.launch { for (ask in asked) syncNow() }
        scope.launch { for (job in outbox) try { send(job) } finally { waiting.remove(job.id) } }
    }

    /** Ask for a sync. Many asks at once become one. */
    fun sync() {
        asked.trySend(Unit)
    }

    fun canSend(): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun startService() {
        if (store.link.value == null || !store.on.value) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, GatewayService::class.java))
        } catch (e: IllegalStateException) {
            // Android 12 and later refuse a start from the background now and then. The heartbeat tries again.
            Log.i(TAG, "Android refused to start the service for now")
        }
    }

    suspend fun pair(server: String, code: String) {
        val answer = api.pair(server, code)
        store.savePairing(server, answer)
        online.value = true
        startService()
        sync()
    }

    suspend fun unpair() {
        val link = store.link.value
        val token = store.token()
        store.forget()
        if (link != null && token != null) {
            try {
                api.unpair(link.server, token)
            } catch (e: IOException) {
                Log.i(TAG, "the server didn't hear that this phone left")
            }
        }
    }

    /** Reports what happened, hands over received texts and takes new ones to send, until there is nothing left to say. */
    suspend fun syncNow() = oneAtATime.withLock {
        try {
            var rounds = 0
            while (rounds++ < 10 && syncOnce()) Unit
            failures = 0
        } catch (e: ApiException) {
            if (e.status == 401) {
                Log.i(TAG, "this phone was removed on the server")
                store.forget()
            } else {
                retryLater()
            }
        } catch (e: IOException) {
            retryLater()
        } catch (e: SerializationException) {
            Log.w(TAG, "the server's answer made no sense", e)
            retryLater()
        }
    }

    private suspend fun syncOnce(): Boolean {
        val link = store.link.value ?: return false
        val token = store.token() ?: run { store.forget(); return false }
        val on = store.on.value
        val results = store.results()
        val received = store.received()
        val request = SyncRequest(status(on), results, received, want = if (on && canSend() && waiting.isEmpty()) link.config.maxBatch.coerceIn(1, 50) else 0)
        val answer = api.sync(link.server, token, request)
        online.value = true
        store.acknowledge(results, received)
        store.saveAnswer(answer)
        for (job in answer.jobs) if (waiting.add(job.id)) outbox.send(job)
        return store.results(1).isNotEmpty() || store.received(1).isNotEmpty()
    }

    /** 5 s, then 10, 20 and so on up to a minute, each a little random so many phones don't return at the same second. */
    private fun retryLater() {
        online.value = false
        val step = (5_000L shl failures.coerceAtMost(4)).coerceAtMost(60_000L)
        failures++
        scope.launch {
            delay(step / 2 + Random.nextLong(step / 2 + 1))
            sync()
        }
    }

    private suspend fun send(job: Job) = awake {
        // Left alone, the server hands the text out again later.
        if (!store.on.value || !canSend()) return@awake
        val manager = Sms.manager(context)
        val parts = if (job.to.isBlank() || job.text.isEmpty()) arrayListOf() else Sms.parts(manager, job.text)
        if (!store.begin(job, parts.size.coerceAtLeast(1))) {
            sync()
            return@awake
        }
        val problem = when {
            parts.isEmpty() -> "RESULT_INVALID_ARGUMENTS"
            // This app sends from the default SIM. A text meant for another one must not leave from the wrong number.
            job.subscriptionId != null -> "SIM_NOT_AVAILABLE"
            isLate(job.expiresAt, Instant.now()) -> "expired"
            else -> try {
                Sms.send(context, manager, job, parts)
                null
            } catch (e: SecurityException) {
                "PERMISSION_DENIED"
            } catch (e: RuntimeException) {
                "RESULT_ERROR_GENERIC_FAILURE"
            }
        }
        if (problem != null) {
            store.answer(job.id, Answer.Failed(problem))
            sync()
        } else {
            // Android lets an app send about 30 parts a minute before it stops and asks the person.
            delay(maxOf(store.link.value?.config?.sendIntervalMs ?: 0, 2_100L * parts.size))
            if (outbox.isEmpty) sync()
        }
    }

    private fun status(on: Boolean): Status {
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        return Status(
            battery = level?.let { it / 100.0 },
            charging = battery?.isCharging,
            appState = if (on) "background" else "paused",
            wakeConnected = wakeConnected.value,
            smsAllowed = canSend(),
            appVersion = BuildConfig.VERSION_NAME,
        )
    }

    /** Keeps the processor on while a text leaves. */
    private suspend fun awake(block: suspend () -> Unit) {
        val lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:send")
        lock.acquire(120_000)
        try {
            block()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    companion object {
        fun of(context: Context): Gateway = (context.applicationContext as App).gateway

        /** A one-time code nobody can use any more shouldn't be sent. */
        fun isLate(expiresAt: String?, now: Instant): Boolean =
            expiresAt != null && runCatching { Instant.parse(expiresAt) }.getOrNull()?.isBefore(now) == true
    }
}
