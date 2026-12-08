package com.joel.magicpulse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat

object PulseStateBus {
    var title: String = "MagicPulse listo"
    var detail: String = "Esperando ruta en Google Maps, música o carga"
    var progress: Float = 0.0f
    var showRoute: Boolean = false
    var listener: (() -> Unit)? = null

    fun update(newTitle: String, newDetail: String, newProgress: Float, isRoute: Boolean) {
        title = newTitle
        detail = newDetail
        progress = newProgress.coerceIn(0f, 1f)
        showRoute = isRoute
        listener?.invoke()
    }
}

class MainActivity : AppCompatActivity() {

    private lateinit var tvOffsetLabel: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("magicpulse_prefs", Context.MODE_PRIVATE)
        val savedY = prefs.getInt("offset_y", 12)

        tvOffsetLabel = findViewById(R.id.tvOffsetLabel)
        val seekY = findViewById<SeekBar>(R.id.seekOffsetY)
        seekY.progress = savedY
        tvOffsetLabel.text = "Posición vertical (Y): ${savedY}dp"

        findViewById<Button>(R.id.btnPermisoOverlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnPermisoNotif).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        findViewById<Button>(R.id.btnToggleService).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
                return@setOnClickListener
            }
            val svcIntent = Intent(this, OverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
        }

        seekY.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                tvOffsetLabel.text = "Posición vertical (Y): ${value}dp"
                prefs.edit().putInt("offset_y", value).apply()
                sendBroadcast(Intent("com.joel.magicpulse.UPDATE_Y").putExtra("y", value))
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        findViewById<Button>(R.id.btnDemoRoute).setOnClickListener {
            PulseStateBus.update(
                newTitle = "Google Maps · 8 min",
                newDetail = "Avanzando hacia destino · 2.4 km restantes",
                newProgress = 0.58f,
                isRoute = true
            )
        }
    }
}

class PulseNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        if (pkg.contains("maps")) {
            val pct = Regex("(\\d+)%").find(text)?.groupValues?.get(1)?.toFloatOrNull()?.div(100f) ?: 0.45f
            PulseStateBus.update(
                newTitle = "Ruta · $title",
                newDetail = if (text.isNotBlank()) text else "Navegación activa",
                newProgress = pct,
                isRoute = true
            )
        } else if (
            pkg.contains("music") ||
            pkg.contains("spotify") ||
            pkg.contains("youtube")
        ) {
            PulseStateBus.update(
                newTitle = "♪ $title",
                newDetail = text.ifBlank { "Reproduciendo audio" },
                newProgress = 0.35f,
                isRoute = false
            )
        }
    }
}

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var capsuleView: View
    private lateinit var params: WindowManager.LayoutParams
    private var expanded = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == "com.joel.magicpulse.UPDATE_Y") {
                val yDp = intent.getIntExtra("y", 12)
                params.y = dpToPx(yDp)
                runCatching { windowManager.updateViewLayout(capsuleView, params) }
            } else if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                if (charging && level >= 0) {
                    val pct = level.toFloat() / scale.toFloat()
                    PulseStateBus.update(
                        newTitle = "Cargando · ${(pct * 100).toInt()}%",
                        newDetail = "Batería conectada",
                        newProgress = pct,
                        isRoute = false
                    )
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        capsuleView = LayoutInflater.from(this).inflate(R.layout.view_magic_capsule, null)

        val prefs = getSharedPreferences("magicpulse_prefs", Context.MODE_PRIVATE)
        val initialY = dpToPx(prefs.getInt("offset_y", 12))

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = initialY
        }

        capsuleView.setOnClickListener {
            expanded = !expanded
            renderCapsule()
        }

        PulseStateBus.listener = {
            capsuleView.post { renderCapsule() }
        }

        val filter = IntentFilter().apply {
            addAction("com.joel.magicpulse.UPDATE_Y")
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        registerReceiver(receiver, filter)

        windowManager.addView(capsuleView, params)
        renderCapsule()
    }

    private fun renderCapsule() {
        val tvTitle = capsuleView.findViewById<TextView>(R.id.tvCompactTitle)
        val expandedPanel = capsuleView.findViewById<LinearLayout>(R.id.expandedPanel)
        val tvDetail = capsuleView.findViewById<TextView>(R.id.tvDetailText)
        val trackContainer = capsuleView.findViewById<FrameLayout>(R.id.routeTrackContainer)
        val progressFill = capsuleView.findViewById<View>(R.id.routeProgressFill)
        val pin = capsuleView.findViewById<TextView>(R.id.tvRoutePin)

        tvTitle.text = PulseStateBus.title
        tvDetail.text = PulseStateBus.detail
        expandedPanel.visibility = if (expanded) View.VISIBLE else View.GONE
        trackContainer.visibility = if (expanded && PulseStateBus.showRoute) View.VISIBLE else View.GONE

        trackContainer.post {
            val totalW = trackContainer.width
            if (totalW > 0) {
                val fillW = (totalW * PulseStateBus.progress).toInt().coerceAtLeast(8)
                progressFill.layoutParams = FrameLayout.LayoutParams(fillW, dpToPx(4)).apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                }
                val maxTravel = (totalW - pin.width).coerceAtLeast(0)
                pin.translationX = maxTravel * PulseStateBus.progress
            }
        }

        runCatching { windowManager.updateViewLayout(capsuleView, params) }
    }

    private fun startForegroundNotification() {
        val channelId = "magicpulse_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "MagicPulse Activo",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle("MagicPulse activo")
            .setContentText("Cápsula dinámica lista")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        startForeground(101, notif)
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        unregisterReceiver(receiver)
        runCatching { windowManager.removeView(capsuleView) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
