package com.kavabanga.alarmapp

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.tabs.TabLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "alarm_app_settings"
        const val PREF_SERVER_URL = "server_url"
        const val PREF_ALARM_SOUND_URI = "alarm_sound_uri"
        const val DEFAULT_SERVER_URL = "ws://tryit.linkpc.net:53333"
        private const val STATUS_REFRESH_INTERVAL_MS = 2000L
    }

    private val statusHandler = Handler(Looper.getMainLooper())
    private var connectionIndicator: View? = null
    private var connectionStatusText: TextView? = null

    private val statusRefreshRunnable = object : Runnable {
        override fun run() {
            refreshConnectionStatus()
            statusHandler.postDelayed(this, STATUS_REFRESH_INTERVAL_MS)
        }
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            startMessagingService()
        } else {
            Toast.makeText(this, "Разрешение на уведомления необходимо для работы службы", Toast.LENGTH_LONG).show()
        }
    }

    private val alarmSoundPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.getParcelableExtra<android.net.Uri>(
            RingtoneManager.EXTRA_RINGTONE_PICKED_URI
        )
        if (result.resultCode == RESULT_OK && uri != null) {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(PREF_ALARM_SOUND_URI, uri.toString())
                .apply()
            Toast.makeText(this, "Звук тревоги сохранён", Toast.LENGTH_SHORT).show()
        }
    }

    private val logExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@registerForActivityResult

        try {
            val messages = AppLogStore.getMessages(this)
            val errors = AppLogStore.getErrors(this)
            val exportText = buildString {
                appendLine("Сообщения")
                appendLine("=========")
                appendLine(messages.ifEmpty { listOf("Записей пока нет") }.joinToString("\n"))
                appendLine()
                appendLine("Ошибки")
                appendLine("=======")
                appendLine(errors.ifEmpty { listOf("Записей пока нет") }.joinToString("\n"))
            }

            val output = contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Не удалось открыть файл для записи")
            output.bufferedWriter(Charsets.UTF_8).use { it.write(exportText) }
            Toast.makeText(this, "Логи сохранены в файл", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось сохранить логи: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val tabs = TabLayout(this).apply {
            addTab(newTab().setText("Управление"))
            addTab(newTab().setText("Настройки"))
            addTab(newTab().setText("Логи"))
        }

        val content = FrameLayout(this)
        root.addView(tabs, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(content, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))
        setContentView(root)

        fun showTab(position: Int) {
            val tabContent = when (position) {
                0 -> createManagementTab()
                1 -> createSettingsTab()
                else -> createLogsTab()
            }
            content.removeAllViews()
            content.addView(tabContent)
        }

        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                showTab(tab.position)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })

        showTab(0)
    }

    override fun onResume() {
        super.onResume()
        statusHandler.removeCallbacks(statusRefreshRunnable)
        statusHandler.post(statusRefreshRunnable)
    }

    override fun onPause() {
        statusHandler.removeCallbacks(statusRefreshRunnable)
        super.onPause()
    }

    private fun createManagementTab(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(50, 50, 50, 50)

        val statusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        connectionIndicator = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.YELLOW)
            }
        }
        statusRow.addView(connectionIndicator, LinearLayout.LayoutParams(24, 24))
        connectionStatusText = TextView(context).apply {
            textSize = 18f
            setPadding(16, 0, 0, 0)
        }
        statusRow.addView(connectionStatusText)
        addView(statusRow)

        addView(TextView(context).apply {
            text = "Зелёный — соединение активно\nКрасный — таймаут / потеря связи\nЖёлтый — служба остановлена"
            textSize = 14f
            setPadding(40, 12, 0, 24)
        })

        addView(Button(context).apply {
            text = "Запустить службу"
            setOnClickListener { checkPermissionsAndStart() }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        addView(Button(context).apply {
            text = "Остановить службу"
            setOnClickListener { stopMessagingService() }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = 16
        })
        refreshConnectionStatus()
    }

    private fun refreshConnectionStatus() {
        val indicator = connectionIndicator ?: return
        val statusText = connectionStatusText ?: return
        val running = isAlarmServiceRunning()
        val latestConnectionEvent = AppLogStore.getMessages(this).lastOrNull { entry ->
            entry.contains("Связь потеряна") ||
                entry.contains("Связь восстановлена") ||
                entry.contains("WebSocket подключён")
        }
        val connectionLost = latestConnectionEvent?.contains("Связь потеряна") == true
        val color: Int
        val label: String

        when {
            !running -> {
                color = Color.YELLOW
                label = "Служба остановлена"
            }
            connectionLost -> {
                color = Color.RED
                label = "Таймаут или потеря связи с сервером"
            }
            else -> {
                color = Color.GREEN
                label = "Соединение активно"
            }
        }

        indicator.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        statusText.text = label
    }

    @Suppress("DEPRECATION")
    private fun isAlarmServiceRunning(): Boolean {
        val activityManager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        return activityManager.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == AlarmService::class.java.name
        }
    }

    private fun createSettingsTab(): View {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

        val serverUrlInput = EditText(this).apply {
            hint = "Адрес WebSocket сервера"
            setText(prefs.getString(PREF_SERVER_URL, DEFAULT_SERVER_URL))
        }

        val saveServerButton = Button(this).apply {
            text = "Сохранить адрес сервера"
            setOnClickListener {
                val serverUrl = serverUrlInput.text.toString().trim()
                if (serverUrl.isEmpty()) {
                    Toast.makeText(context, "Введите адрес сервера", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                prefs.edit()
                    .putString(PREF_SERVER_URL, serverUrl)
                    .apply()

                AlarmService.restart(context)
                Toast.makeText(context, "Адрес сервера сохранён", Toast.LENGTH_SHORT).show()
            }
        }

        val alarmSoundButton = Button(this).apply {
            text = "Выбрать звук тревоги"
            setOnClickListener {
                val currentUri = prefs.getString(PREF_ALARM_SOUND_URI, null)
                val current = if (currentUri.isNullOrBlank()) null else android.net.Uri.parse(currentUri)

                val pickerIntent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                    putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                    if (current != null) {
                        putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, current)
                    }
                }
                alarmSoundPicker.launch(pickerIntent)
            }
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 50, 50, 50)

            addView(TextView(context).apply {
                text = "WebSocket сервер"
                textSize = 18f
            })
            addView(serverUrlInput)
            addView(saveServerButton)
            addView(TextView(context).apply {
                text = "Сигнал тревоги"
                textSize = 18f
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 32
            })
            addView(alarmSoundButton)
        }
    }

    private fun createLogsTab(): View {
        var showingErrors = false
        val logsText = TextView(this).apply {
            textSize = 14f
            setTextIsSelectable(true)
            setPadding(16, 16, 16, 16)
        }
        val messagesButton = Button(this).apply { text = "Сообщения" }
        val errorsButton = Button(this).apply { text = "Ошибки" }

        fun refreshLogs() {
            val logs = if (showingErrors) {
                AppLogStore.getErrors(this)
            } else {
                AppLogStore.getMessages(this)
            }
            logsText.text = if (logs.isEmpty()) "Записей пока нет" else logs.joinToString("\n\n")
            messagesButton.isEnabled = showingErrors
            errorsButton.isEnabled = !showingErrors
        }

        messagesButton.setOnClickListener {
            showingErrors = false
            refreshLogs()
        }
        errorsButton.setOnClickListener {
            showingErrors = true
            refreshLogs()
        }

        val categorySelector = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(messagesButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(errorsButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        val refreshButton = Button(this).apply {
            text = "Обновить"
            setOnClickListener { refreshLogs() }
        }
        val clearButton = Button(this).apply {
            text = "Очистить лог"
            setOnClickListener {
                if (showingErrors) {
                    AppLogStore.clearErrors(this@MainActivity)
                } else {
                    AppLogStore.clearMessages(this@MainActivity)
                }
                refreshLogs()
                Toast.makeText(context, "Лог очищен", Toast.LENGTH_SHORT).show()
            }
        }
        val exportButton = Button(this).apply {
            text = "Выгрузить логи в файл"
            setOnClickListener {
                val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(Date())
                logExportLauncher.launch("alarm-logs-$timestamp.txt")
            }
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(refreshButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(clearButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val scrollView = ScrollView(this).apply {
            addView(logsText)
        }

        refreshLogs()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(categorySelector)
            addView(actions)
            addView(exportButton)
            addView(scrollView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ))
        }
    }

    private fun checkPermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            when {
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED -> startMessagingService()
                else -> requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            startMessagingService()
        }
    }

    private fun startMessagingService() {
        val serviceIntent = Intent(this, AlarmService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)
        Toast.makeText(this, "Служба запущена", Toast.LENGTH_SHORT).show()
        statusHandler.postDelayed(statusRefreshRunnable, 500)
    }

    private fun stopMessagingService() {
        val serviceIntent = Intent(this, AlarmService::class.java)
        stopService(serviceIntent)
        Toast.makeText(this, "Служба остановлена", Toast.LENGTH_SHORT).show()
        statusHandler.postDelayed(statusRefreshRunnable, 500)
    }
}
