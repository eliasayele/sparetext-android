package dev.sparetext.gateway

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Request

/**
 * Keeps the gateway alive with a quiet notification. It holds one connection open, so a text to
 * send reaches the phone within a second, and asks the server once a minute in case that
 * connection is broken without saying so.
 */
class GatewayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running = false
    private var call: Call? = null

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            call?.cancel()
            Gateway.of(this@GatewayService).sync()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val gateway = Gateway.of(this)
        try {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
            ServiceCompat.startForeground(this, 1, notification(null), type)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Android refused the foreground service", e)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            begin(gateway)
        }
        gateway.sync()
        return START_STICKY
    }

    private fun begin(gateway: Gateway) {
        scope.launch {
            combine(gateway.store.link, gateway.store.on) { link, on -> link != null && on }.distinctUntilChanged().collect { wanted ->
                if (!wanted) stopSelf()
            }
        }
        scope.launch {
            gateway.online.collect { getSystemService(NotificationManager::class.java).notify(1, notification(it)) }
        }
        scope.launch {
            while (isActive) {
                delay((gateway.store.link.value?.config?.pollSeconds ?: 60).coerceIn(15, 3600) * 1000L)
                gateway.sync()
            }
        }
        scope.launch(Dispatchers.IO) {
            gateway.store.link.map { it?.wakeUrl }.distinctUntilChanged().collect { url ->
                call?.cancel()
                if (url != null) launch { listen(gateway, url) }
            }
        }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        scheduleHeartbeat(this)
    }

    /**
     * Reads one line of JSON at a time from an open connection, in ntfy's format. A line only ever
     * says "look now". It never holds a number or a word of a text.
     */
    private suspend fun listen(gateway: Gateway, url: String) {
        val client = gateway.api.client.newBuilder().readTimeout(150, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()
        var wait = 1_000L
        while (scope.isActive && gateway.store.link.value?.wakeUrl == url) {
            val c = client.newCall(Request.Builder().url("${url.trimEnd('/')}/json").build())
            call = c
            val guard = scope.launch { try { awaitCancellation() } finally { c.cancel() } }
            try {
                c.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("the wake address answered ${response.code}")
                    val source = response.body.source()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        val event = runCatching { wire.parseToJsonElement(line).jsonObject["event"]?.jsonPrimitive?.content }.getOrNull()
                        gateway.wakeConnected.value = true
                        wait = 1_000L
                        if (event == "open" || event == "message") gateway.sync()
                    }
                }
            } catch (e: IOException) {
                Log.i(TAG, "the wake connection closed, dialling again")
            } finally {
                guard.cancel()
                gateway.wakeConnected.value = false
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(60_000L)
        }
    }

    private fun notification(online: Boolean?): Notification {
        val channel = NotificationChannel("gateway", "Gateway", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "gateway")
            .setSmallIcon(R.drawable.ic_stat_sparetext)
            .setContentTitle(if (online == false) "Trying to reach the server" else "Ready to send and receive")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    override fun onDestroy() {
        if (running) {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
            if (Gateway.of(this).let { it.store.link.value == null || !it.store.on.value }) cancelHeartbeat(this)
        }
        call?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private fun heartbeat(context: Context) =
            PendingIntent.getBroadcast(context, 0, Intent(context, HeartbeatReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)

        /** Every ten minutes, also while the phone sleeps. */
        fun scheduleHeartbeat(context: Context) {
            context.getSystemService(AlarmManager::class.java)
                .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 600_000, heartbeat(context))
        }

        fun cancelHeartbeat(context: Context) {
            context.getSystemService(AlarmManager::class.java).cancel(heartbeat(context))
        }
    }
}
