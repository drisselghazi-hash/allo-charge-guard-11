package com.example.simpleguard

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var btnToggle: Button
    private lateinit var btnStopAlarm: Button
    private val ui = Handler(Looper.getMainLooper())
    private val refresher = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 700)
        }
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasMic()) startGuard() else status.text = "فعّل إذن الميكروفون من إعدادات التطبيق"
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(40, 80, 40, 40)
        }
        status = TextView(this).apply { textSize = 18f }
        btnToggle = Button(this).apply { setOnClickListener { onToggle() } }
        btnStopAlarm = Button(this).apply {
            text = "إيقاف الرنين (وجه / بصمة)"
            setOnClickListener {
                authenticate { startService(serviceIntent(GuardService.ACTION_STOP_ALARM)) }
            }
        }
        root.addView(status)
        root.addView(btnToggle)
        root.addView(btnStopAlarm)
        setContentView(root)

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra(GuardService.EXTRA_ALARM, false) == true && GuardService.ringing) {
            i.removeExtra(GuardService.EXTRA_ALARM)
            authenticate { startService(serviceIntent(GuardService.ACTION_STOP_ALARM)) }
        }
    }

    override fun onResume() {
        super.onResume()
        ui.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(refresher)
    }

    private fun refresh() {
        btnToggle.text = if (GuardService.running) "إيقاف الحماية" else "تشغيل الحماية"
        btnStopAlarm.isEnabled = GuardService.ringing
        status.text = when {
            GuardService.ringing -> "🚨 الرنين شغّال — تحقق بالوجه أو البصمة"
            GuardService.running -> "✅ الحماية تعمل: قل allo ليرنّ الهاتف، أو ضعه على الشاحن ليحرسه"
            else -> "الحماية متوقفة"
        }
    }

    private fun onToggle() {
        if (GuardService.running) {
            authenticate { startService(serviceIntent(GuardService.ACTION_STOP_ALL)) }
        } else {
            val need = mutableListOf<String>()
            if (!hasMic()) need += Manifest.permission.RECORD_AUDIO
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) need += Manifest.permission.POST_NOTIFICATIONS
            if (need.isEmpty()) startGuard() else permLauncher.launch(need.toTypedArray())
        }
    }

    private fun startGuard() {
        ContextCompat.startForegroundService(this, serviceIntent(GuardService.ACTION_START))
        askIgnoreBatteryOptimizations()
    }

    private fun askIgnoreBatteryOptimizations() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName"))
                )
            } catch (_: Exception) {}
        }
    }

    private fun serviceIntent(action: String) =
        Intent(this, GuardService::class.java).setAction(action)

    private fun hasMic() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** يطلب بصمة/وجه (أو رمز القفل كبديل) ثم ينفّذ الإجراء */
    private fun authenticate(onSuccess: () -> Unit) {
        val authenticators = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(authenticators) !=
            BiometricManager.BIOMETRIC_SUCCESS
        ) {
            // لا توجد بصمة/وجه/قفل مسجّل في الهاتف: نسمح بالإيقاف حتى لا يعلق الرنين
            onSuccess()
            return
        }
        val prompt = BiometricPrompt(
            this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }
            })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("تحقق الهوية")
                .setSubtitle("الوجه أو البصمة")
                .setAllowedAuthenticators(authenticators)
                .build()
        )
    }
}
