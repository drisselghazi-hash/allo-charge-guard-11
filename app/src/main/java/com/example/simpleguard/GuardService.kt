package com.example.simpleguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlin.math.abs
import kotlin.math.sqrt

class GuardService : Service(), SensorEventListener {

    companion object {
        const val ACTION_START = "com.example.simpleguard.START"
        const val ACTION_STOP_ALARM = "com.example.simpleguard.STOP_ALARM"
        const val ACTION_STOP_ALL = "com.example.simpleguard.STOP_ALL"
        const val EXTRA_ALARM = "alarm"

        private const val CH_SERVICE = "guard_service"
        private const val CH_ALARM = "guard_alarm"
        private const val ID_SERVICE = 1
        private const val ID_ALARM = 2

        // مدة الانتظار بعد توصيل الشاحن قبل تفعيل الحماية (مللي ثانية)
        private const val ARM_DELAY_MS = 10_000L
        // حساسية اللمس/الرفع: كلما صغر الرقم زادت الحساسية (م/ث²)
        private const val MOTION_THRESHOLD = 0.6f

        @Volatile var running = false
        @Volatile var ringing = false
        @Volatile var voiceStopOk = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var sensorManager: SensorManager

    private var charging = false
    private var armedAt = Long.MAX_VALUE
    private var lastMag = 0f
    private var ringByVoice = false
    private var pulseSilent = false
    private val mutedStreams = mutableListOf<Int>()

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_POWER_CONNECTED -> {
                    charging = true
                    armedAt = System.currentTimeMillis() + ARM_DELAY_MS
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    val wasArmed = isArmed()
                    charging = false
                    armedAt = Long.MAX_VALUE
                    // سحب الشاحن بعد التفعيل = محاولة أخذ الهاتف
                    if (wasArmed && !ringing) startAlarm("تم سحب الشاحن من الهاتف", false)
                }
            }
        }
    }

    // يقطع الرنين ثانيتين ونصفاً كل بضع ثوانٍ ليسمع الميكروفون كلمة Stop
    private val pulseRunnable = object : Runnable {
        override fun run() {
            if (!ringing) return
            val p = player ?: return
            try {
                if (pulseSilent) {
                    p.start()
                    pulseSilent = false
                    main.postDelayed(this, 3000)
                } else {
                    p.pause()
                    pulseSilent = true
                    main.postDelayed(this, 2500)
                }
            } catch (_: Exception) {}
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_ALARM -> {
                stopAlarm()
                return START_STICKY
            }
            ACTION_STOP_ALL -> {
                shutdown()
                return START_NOT_STICKY
            }
        }
        if (!running) begin()
        return START_STICKY
    }

    private fun begin() {
        running = true
        ServiceCompat.startForeground(
            this, ID_SERVICE, serviceNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "simpleguard:service").apply { acquire() }

        charging = isChargingNow()
        armedAt = if (charging) System.currentTimeMillis() + ARM_DELAY_MS else Long.MAX_VALUE

        registerReceiver(powerReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        })

        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }

        muteBeeps()
        startListening()
    }

    private fun shutdown() {
        stopAlarm()
        running = false
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        sensorManager.unregisterListener(this)
        try { unregisterReceiver(powerReceiver) } catch (_: Exception) {}
        restoreSound()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) {
            running = false
            main.removeCallbacksAndMessages(null)
            recognizer?.destroy()
            sensorManager.unregisterListener(this)
            try { unregisterReceiver(powerReceiver) } catch (_: Exception) {}
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        ringing = false
        voiceStopOk = false
        restoreSound()
        player?.release()
        super.onDestroy()
    }

    // ---------- كتم صوت بدء/انتهاء الاستماع ----------

    private fun muteBeeps() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val streams = intArrayOf(
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_NOTIFICATION,
            AudioManager.STREAM_SYSTEM
        )
        for (s in streams) {
            try {
                if (!am.isStreamMute(s)) {
                    am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0)
                    mutedStreams.add(s)
                }
            } catch (_: Exception) {}
        }
    }

    private fun restoreSound() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        for (s in mutedStreams) {
            try { am.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
        }
        mutedStreams.clear()
    }

    // ---------- الميزة 1: الكلمات الصوتية ----------

    private fun startListening() {
        if (!running) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    handleSpeech(results)
                    restartListening(300)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    handleSpeech(partialResults)
                }
                override fun onError(error: Int) {
                    restartListening(1000)
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            })
        }
    }

    private fun restartListening(delayMs: Long) {
        main.postDelayed({ startListening() }, delayMs)
    }

    private fun canVoiceStop(): Boolean =
        GuardSettings.stopEnabled(this) && (ringByVoice || GuardSettings.stopForTheft(this))

    private fun handleSpeech(bundle: Bundle?) {
        val list = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        if (list.isEmpty()) return
        val tokens = list.flatMap { GuardSettings.tokens(it) }.toSet()

        if (ringing) {
            if (canVoiceStop() && tokens.any { it in GuardSettings.stopWords }) stopAlarm()
            return
        }
        val wake = GuardSettings.activeWords(this)
        if (tokens.any { it in wake }) startAlarm("تم سماع كلمة النداء", true)
    }

    // ---------- الميزة 2: الشحن + اللمس/الرفع ----------

    private fun isChargingNow(): Boolean {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun isArmed() = charging && System.currentTimeMillis() >= armedAt

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
        val mag = sqrt(x * x + y * y + z * z)
        if (lastMag != 0f && isArmed() && !ringing && abs(mag - lastMag) > MOTION_THRESHOLD) {
            startAlarm("تم لمس أو رفع الهاتف أثناء الشحن", false)
        }
        lastMag = mag
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------- الرنين ----------

    private fun startAlarm(reason: String, byVoice: Boolean) {
        if (ringing) return
        ringing = true
        ringByVoice = byVoice
        voiceStopOk = canVoiceStop()
        pulseSilent = false

        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) {}

        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(applicationContext, uri)
                isLooping = true
                prepare()
                start()
            }
        } catch (_: Exception) {}

        vibrate(true)
        if (voiceStopOk) main.postDelayed(pulseRunnable, 3000)

        val open = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_ALARM, true)
        }
        val pi = PendingIntent.getActivity(
            this, 10, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val hint = if (voiceStopOk) "قل Stop أو اضغط للتحقق" else "اضغط للتحقق بالوجه أو البصمة"
        val n = NotificationCompat.Builder(this, CH_ALARM)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("🚨 الرنين شغّال")
            .setContentText("$reason — $hint")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .build()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID_ALARM, n)

        try { startActivity(open) } catch (_: Exception) {}
    }

    private fun stopAlarm() {
        main.removeCallbacks(pulseRunnable)
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        player = null
        vibrate(false)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID_ALARM)
        ringing = false
        voiceStopOk = false
        // إعادة تسليح الحماية بعد فترة قصيرة
        if (charging) armedAt = System.currentTimeMillis() + ARM_DELAY_MS
    }

    @Suppress("DEPRECATION")
    private fun vibrate(on: Boolean) {
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (!on) { v.cancel(); return }
        if (Build.VERSION.SDK_INT >= 26) {
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0))
        } else {
            v.vibrate(longArrayOf(0, 800, 400), 0)
        }
    }

    // ---------- الإشعارات ----------

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "الحماية", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM, "الإنذار", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
            }
        )
    }

    private fun serviceNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CH_SERVICE)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Simple Guard يعمل")
            .setContentText("يستمع لكلماتك ويحرس الهاتف أثناء الشحن")
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }
}
