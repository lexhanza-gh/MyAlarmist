package com.kavabanga.alarmapp

import android.app.*
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.AudioAttributes
import android.net.Uri
import android.util.Log
import okhttp3.*

class AlarmService : Service() {

    private var mediaPlayer: MediaPlayer? = null
    private var webSocket: WebSocket? = null
    private val client = OkHttpClient()

    private val handler = Handler(Looper.getMainLooper())
    private var lastPingTime = System.currentTimeMillis()
    private val PING_TIMEOUT = 30000L

    private var snoozeUntil = 0L
    private var unmuteRunnable: Runnable? = null
    private var activeAlarmMessage: String? = null
    private var pingConnectionLost = false

    private var reconnectRunnable: Runnable? = null
    private var reconnectAttempt = 0
    private val RECONNECT_DELAY_MS = 5000L
    private val MAX_RECONNECT_DELAY_MS = 60000L
    private var isDestroyed = false

    companion object {
        const val PREFS_NAME = "alarm_app_settings"
        const val PREF_SERVER_URL = "server_url"
        const val PREF_ALARM_SOUND_URI = "alarm_sound_uri"
        const val DEFAULT_SERVER_URL = "ws://tryit.linkpc.net:53333"

        const val ACTION_MUTE = "com.kavabanga.alarmapp.ACTION_MUTE"
        const val ACTION_STOP_SOUND = "com.kavabanga.alarmapp.ACTION_STOP_SOUND"
        const val ACTION_UNMUTE = "com.kavabanga.alarmapp.ACTION_UNMUTE"
        const val ACTION_STOP_SERVICE = "com.kavabanga.alarmapp.ACTION_STOP_SERVICE"
        const val ACTION_RESTART_SERVICE = "com.kavabanga.alarmapp.ACTION_RESTART_SERVICE"
        const val EXTRA_MUTE_DURATION_MS = "mute_duration_ms"
        const val CHANNEL_STATUS_ID = "service_status_channel"
        const val CHANNEL_ALARM_ID = "alarm_alert_channel"
        const val FOREGROUND_NOTIFICATION_ID = 1
        const val ALARM_NOTIFICATION_ID = 2
        private const val TAG = "AlarmService"

        fun stop(context: Context) {
            context.stopService(Intent(context, AlarmService::class.java))
        }

        fun restart(context: Context) {
            val intent = Intent(context, AlarmService::class.java)
                .setAction(ACTION_RESTART_SERVICE)
            ContextCompat.startForegroundService(context, intent)
        }

        fun getServerUrl(context: Context): String {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(PREF_SERVER_URL, DEFAULT_SERVER_URL)
                ?: DEFAULT_SERVER_URL
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val statusChannel = NotificationChannel(
                CHANNEL_STATUS_ID,
                "Статус фоновой службы",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Показывает, что мониторинг активен"
                setShowBadge(false)
            }

            val alarmChannel = NotificationChannel(
                CHANNEL_ALARM_ID,
                "Экстренные тревоги",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Громкие уведомления при срабатывании тревоги"
                enableVibration(true)
            }

            manager.createNotificationChannels(listOf(statusChannel, alarmChannel))
        }
    }

    private fun startForegroundServiceNotification(statusText: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_STATUS_ID)
            .setContentTitle("Служба мониторинга")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        startForeground(FOREGROUND_NOTIFICATION_ID, notification)
    }

    private fun showAlarmNotification(alarmTitle: String, alarmMessage: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val muteIntent = Intent(this, AlarmService::class.java).apply {
            action = ACTION_MUTE
            putExtra(EXTRA_MUTE_DURATION_MS, 5 * 60 * 1000L)
        }
        val muteFivePendingIntent = PendingIntent.getService(
            this, 5, muteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val muteFifteenIntent = Intent(this, AlarmService::class.java).apply {
            action = ACTION_MUTE
            putExtra(EXTRA_MUTE_DURATION_MS, 15 * 60 * 1000L)
        }
        val muteFifteenPendingIntent = PendingIntent.getService(
            this, 15, muteFifteenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val unmuteIntent = Intent(this, AlarmService::class.java)
            .setAction(ACTION_UNMUTE)
        val unmutePendingIntent = PendingIntent.getService(
            this, 16, unmuteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val activityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this, 17, activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val alarmNotification = NotificationCompat.Builder(this, CHANNEL_ALARM_ID)
            .setContentTitle(alarmTitle)
            .setContentText(alarmMessage)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(android.R.drawable.ic_lock_silent_mode_off, "Приглушить на 5 мин", muteFivePendingIntent)
            .addAction(android.R.drawable.ic_lock_silent_mode_off, "Приглушить на 15 мин", muteFifteenPendingIntent)
            .addAction(android.R.drawable.ic_lock_silent_mode_off, "Отключить глушение", unmutePendingIntent)
            .build()

        manager.notify(ALARM_NOTIFICATION_ID, alarmNotification)
    }

    private fun getAlarmSoundUri(): Uri? {
        val savedUri = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PREF_ALARM_SOUND_URI, null)

        return if (savedUri.isNullOrBlank()) {
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        } else {
            Uri.parse(savedUri)
        }
    }

    private fun triggerAlarm(message: String) {
        if (isMuted()) return

        activeAlarmMessage = message
        showAlarmNotification("ВНИМАНИЕ! ТРЕВОГА!", message)

        if (mediaPlayer?.isPlaying == true) return
        stopAlarmSound()

        val alarmUri = getAlarmSoundUri()
        try {
            if (alarmUri == null) throw IllegalStateException("Alarm sound URI is unavailable")

            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@AlarmService, alarmUri)
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Не удалось запустить звук тревоги", e)
            mediaPlayer = null
        }
    }

    private fun stopAlarmSound() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка при остановке звука тревоги", e)
        } finally {
            mediaPlayer = null
        }
    }

    private fun muteAlarm(durationMs: Long) {
        snoozeUntil = System.currentTimeMillis() + durationMs
        stopAlarmSound()

        val minutes = durationMs / 1000 / 60
        startForegroundServiceNotification("В режиме тишины на $minutes мин.")

        unmuteRunnable?.let { handler.removeCallbacks(it) }
        unmuteRunnable = Runnable {
            if (System.currentTimeMillis() >= snoozeUntil) {
                startForegroundServiceNotification("Мониторинг сервера запущен")
            }
        }
        handler.postDelayed(unmuteRunnable!!, durationMs)
    }

    private fun isMuted(): Boolean = System.currentTimeMillis() < snoozeUntil

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        startForegroundServiceNotification("Мониторинг сервера запущен")

        isDestroyed = false
        lastPingTime = System.currentTimeMillis()
        pingConnectionLost = false
        startWebSocket()
        handler.post(watchdogRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_MUTE -> {
                val duration = intent.getLongExtra(EXTRA_MUTE_DURATION_MS, 5 * 60 * 1000L)
                muteAlarm(duration)
            }
            ACTION_UNMUTE -> {
                snoozeUntil = 0L
                unmuteRunnable?.let { handler.removeCallbacks(it) }
                unmuteRunnable = null
                startForegroundServiceNotification("Мониторинг сервера запущен")
                activeAlarmMessage?.let { triggerAlarm(it) }
            }
            ACTION_STOP_SOUND -> stopAlarmSound()
            ACTION_STOP_SERVICE -> {
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            ACTION_RESTART_SERVICE -> restartMessageConnection()
        }
        return START_STICKY
    }

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (!pingConnectionLost && System.currentTimeMillis() - lastPingTime > PING_TIMEOUT) {
                pingConnectionLost = true
                AppLogStore.add(this@AlarmService, "Связь потеряна: не получен PING более 30 секунд")
                if (!isMuted()) {
                    triggerAlarm("Потеряна связь с сервером!")
                }
            }
            handler.postDelayed(this, 5000)
        }
    }

    private fun restartMessageConnection() {
        reconnectAttempt = 0
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        reconnectRunnable = null
        webSocket?.cancel()
        webSocket = null
        lastPingTime = System.currentTimeMillis()
        startWebSocket()
    }

    private fun scheduleReconnect() {
        if (isDestroyed) return

        reconnectRunnable?.let { handler.removeCallbacks(it) }
        val delay = (RECONNECT_DELAY_MS * (1L shl reconnectAttempt.coerceAtMost(4)))
            .coerceAtMost(MAX_RECONNECT_DELAY_MS)
        reconnectAttempt++

        reconnectRunnable = Runnable {
            reconnectRunnable = null
            if (!isDestroyed) startWebSocket()
        }
        handler.postDelayed(reconnectRunnable!!, delay)
    }

    private fun startWebSocket() {
        val serverUrl = getServerUrl(this)
        val request = try {
            Request.Builder().url(serverUrl).build()
        } catch (e: Exception) {
            Log.e(TAG, "Некорректный URL сервера: $serverUrl", e)
            AppLogStore.add(this, "Ошибка адреса WebSocket: $serverUrl")
            scheduleReconnect()
            return
        }

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                handler.post {
                    reconnectRunnable?.let { handler.removeCallbacks(it) }
                    reconnectRunnable = null
                    reconnectAttempt = 0
                    lastPingTime = System.currentTimeMillis()

                    if (pingConnectionLost) {
                        pingConnectionLost = false
                        AppLogStore.add(this@AlarmService, "Связь восстановлена: WebSocket подключён")
                    }
                    stopAlarmSound()
                    activeAlarmMessage = null

                    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    manager.cancel(ALARM_NOTIFICATION_ID)
                    startForegroundServiceNotification("Мониторинг сервера запущен")
                    Log.i(TAG, "WebSocket подключен")
                    AppLogStore.add(this@AlarmService, "WebSocket подключён")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                lastPingTime = System.currentTimeMillis()
                handler.post {
                    if (pingConnectionLost) {
                        pingConnectionLost = false
                        AppLogStore.add(this@AlarmService, "Связь восстановлена: получено сообщение от сервера")
                    }
                    if (text != "PING") {
                        AppLogStore.add(this@AlarmService, "Получено сообщение: $text")
                    }
                    when {
                        text == "PING" -> Unit
                        text.startsWith("ALARM:") -> {
                            val reason = text.substringAfter("ALARM:")
                            if (!isMuted()) triggerAlarm("ТРЕВОГА: $reason")
                        }
                        text.startsWith("TEXT:") -> {
                            val message = text.substringAfter("TEXT:")
                            showAlarmNotification("Сообщение от сервера", message)
                        }
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.w(TAG, "WebSocket закрыт: code=$code, reason=$reason")
                handler.post {
                    if (!isDestroyed && this@AlarmService.webSocket === webSocket) {
                        AppLogStore.add(this@AlarmService, "WebSocket закрыт: code=$code, причина=$reason")
                        this@AlarmService.webSocket = null
                        scheduleReconnect()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "Ошибка WebSocket: ${t.message}")
                handler.post {
                    if (!isDestroyed && this@AlarmService.webSocket === webSocket) {
                        AppLogStore.add(this@AlarmService, "Ошибка WebSocket: ${t.message ?: "неизвестная ошибка"}")
                        this@AlarmService.webSocket = null
                        scheduleReconnect()
                    }
                }
            }
        })
    }

    override fun onDestroy() {
        isDestroyed = true
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        reconnectRunnable = null
        handler.removeCallbacks(watchdogRunnable)
        unmuteRunnable?.let { handler.removeCallbacks(it) }
        webSocket?.close(1000, "Service destroyed")
        webSocket = null
        stopAlarmSound()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
