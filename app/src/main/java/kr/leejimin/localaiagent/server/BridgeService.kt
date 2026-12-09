package kr.leejimin.localaiagent.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kr.leejimin.localaiagent.AgentApplication
import kr.leejimin.localaiagent.MainActivity
import kr.leejimin.localaiagent.R

/** Owns the bridge server instance and publishes its status to the UI. */
object Bridge {
    private val _status = MutableStateFlow(BridgeStatus())
    val status: StateFlow<BridgeStatus> = _status
    private var server: BridgeServer? = null

    fun start(context: Context) {
        context.startForegroundService(Intent(context, BridgeService::class.java))
    }

    fun stop(context: Context) {
        runCatching { context.stopService(Intent(context, BridgeService::class.java)) }
        stopInternal()
    }

    internal fun startServer(context: Context, port: Int): BridgeStatus {
        stopInternal()
        val app = AgentApplication.instance
        val routes = BridgeRoutes(app.prefs, app.db, app.tools, app.engine, app.gateway)
        val created = BridgeServer(
            port = port,
            handler = { request, body, out -> routes.handle(request, body, out) },
            onStatus = { _status.value = it },
        )
        val status = try {
            created.start()
        } catch (e: Exception) {
            BridgeStatus(running = false, port = port, address = BridgeServer.localIp(), lastError = e.message ?: "포트를 열 수 없어요")
        }
        _status.value = status
        server = if (status.running) created else null
        if (status.running) app.prefs.bridgeEnabled = true
        return status
    }

    internal fun stopInternal() {
        server?.stop()
        server = null
        _status.value = _status.value.copy(running = false)
    }

    fun refreshStatus() {
        server?.let { _status.value = it.status() }
    }
}

class BridgeService : Service() {
    private var server: BridgeServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Bridge.stopInternal()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification("준비 중"))
        val app = AgentApplication.instance
        val port = app.prefs.bridgePort
        val status = Bridge.startServer(this, port)
        server = null
        val manager = getSystemService(NotificationManager::class.java)
        if (status.running) {
            manager.notify(NOTIFICATION_ID, buildNotification("${status.webUrl} · 요청 ${status.requests}"))
            return START_STICKY
        }
        // Port busy or bind failure: do not keep a dead foreground service or auto-retry on launch.
        app.prefs.bridgeEnabled = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Bridge.stopInternal()
        super.onDestroy()
    }

    private fun buildNotification(detail: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, BridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("탭 에이전트 브리지")
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setOngoing(true)
            .addAction(0, "중지", stop)
            .setContentIntent(open)
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "탭 에이전트 브리지", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "같은 Wi-Fi의 폰에서 접속하는 로컬 서버"
                },
            )
        }
    }

    companion object {
        const val CHANNEL_ID = "agent_bridge"
        const val NOTIFICATION_ID = 2001
        const val ACTION_STOP = "kr.leejimin.localaiagent.STOP_BRIDGE"
    }
}
