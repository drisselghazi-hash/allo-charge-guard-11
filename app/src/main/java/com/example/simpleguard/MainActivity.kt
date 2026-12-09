package com.example.simpleguard

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatCheckBox
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val cPrimary = Color.parseColor("#3949AB")
    private val cDark = Color.parseColor("#1A237E")
    private val cGreen = Color.parseColor("#2E7D32")
    private val cRed = Color.parseColor("#C62828")
    private val cGray = Color.parseColor("#9E9E9E")
    private val cText = Color.parseColor("#212121")
    private val cSub = Color.parseColor("#616161")

    private lateinit var dot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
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
            if (hasMic()) startGuard()
            else Toast.makeText(this, "فعّل إذن الميكروفون من إعدادات التطبيق", Toast.LENGTH_LONG).show()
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

        setContentView(buildUi())
        handleIntent(intent)
    }

    // ---------------- الواجهة ----------------

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F1F3F9"))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(32))
        }
        scroll.addView(root)

        // الرأس
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(24), dp(16), dp(24))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(cPrimary, cDark)
            ).apply { cornerRadius = dp(20).toFloat() }
        }
        header.addView(label("🛡️", 44f, Color.WHITE, center = true))
        header.addView(label("Simple Guard", 26f, Color.WHITE, bold = true, center = true))
        header.addView(label("حارس هاتفك: يرنّ عند ندائك وعند لمسه", 14f, Color.parseColor("#D9DEFF"), center = true))
        root.addView(header, lp(0))

        // بطاقة الحالة
        val statusCard = card()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(cGray)
            }
        }
        row.addView(dot, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(12) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusTitle = label("", 18f, cText, bold = true)
        statusSub = label("", 13f, cSub)
        col.addView(statusTitle)
        col.addView(statusSub)
        row.addView(col)
        statusCard.addView(row)
        btnToggle = button().apply { setOnClickListener { onToggle() } }
        statusCard.addView(btnToggle, lpH(14, 52))
        root.addView(statusCard, lp(12))

        // بطاقة الكلمات
        val wordsCard = card()
        wordsCard.addView(label("🔊 ابحث عن هاتفي بصوتك", 17f, cText, bold = true))
        wordsCard.addView(label("اختر الكلمات التي يرنّ الهاتف عند سماعها (واحدة أو أكثر)", 13f, cSub))
        val enabled = GuardSettings.enabledIds(this)
        for (w in GuardSettings.ALL_WORDS) {
            val cb = checkbox(w.label, w.id in enabled) { btn, checked ->
                onWordToggled(w.id, checked, btn)
            }
            wordsCard.addView(cb, lp(6))
        }
        root.addView(wordsCard, lp(12))

        // بطاقة كلمة Stop
        val stopCard = card()
        stopCard.addView(label("🛑 إيقاف الرنين بالصوت", 17f, cText, bold = true))
        stopCard.addView(label("قل Stop أو ستوب قرب الهاتف فيتوقف الرنين دون بصمة", 13f, cSub))
        val cbTheft = checkbox(
            "السماح لـ Stop بإيقاف إنذار السرقة أيضاً (غير مستحسن)",
            GuardSettings.stopForTheft(this)
        ) { _, checked -> GuardSettings.setStopForTheft(this, checked) }
        cbTheft.isEnabled = GuardSettings.stopEnabled(this)
        val cbStop = checkbox("تفعيل كلمة Stop  |  ستوب", GuardSettings.stopEnabled(this)) { _, checked ->
            GuardSettings.setStopEnabled(this, checked)
            cbTheft.isEnabled = checked
        }
        stopCard.addView(cbStop, lp(6))
        stopCard.addView(cbTheft, lp(2))
        root.addView(stopCard, lp(12))

        // بطاقة الشحن
        val chargeCard = card()
        chargeCard.addView(label("🔌 حراسة الشحن", 17f, cText, bold = true))
        chargeCard.addView(
            label(
                "ضع الهاتف على الشاحن: يرنّ عند لمسه أو رفعه أو سحب الشاحن. " +
                    "لا يتوقف هذا الإنذار إلا بالوجه أو البصمة.",
                13f, cSub
            )
        )
        btnStopAlarm = button("إيقاف الرنين (وجه / بصمة)").apply {
            setOnClickListener {
                authenticate { startService(serviceIntent(GuardService.ACTION_STOP_ALARM)) }
            }
        }
        chargeCard.addView(btnStopAlarm, lpH(14, 52))
        root.addView(chargeCard, lp(12))

        root.addView(
            label("تأكد من إذن الميكروفون والإشعارات، واستثناء التطبيق من توفير البطارية.", 12f, cSub),
            lp(16)
        )
        return scroll
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun lp(top: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun lpH(top: Int, heightDp: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp)
    ).apply { topMargin = dp(top) }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Color.WHITE, 16, Color.parseColor("#E3E7F0"))
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    private fun label(
        s: String, size: Float, color: Int,
        bold: Boolean = false, center: Boolean = false
    ) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        if (center) gravity = Gravity.CENTER
    }

    private fun button(t: String = "") = Button(this).apply {
        text = t
        setTextColor(Color.WHITE)
        textSize = 16f
        isAllCaps = false
        stateListAnimator = null
    }

    private fun paint(b: Button, color: Int) {
        b.background = rounded(color, 14)
    }

    private fun checkbox(
        t: String, checked: Boolean, onChange: (CompoundButton, Boolean) -> Unit
    ) = AppCompatCheckBox(this).apply {
        text = t
        textSize = 16f
        setTextColor(cText)
        isChecked = checked
        buttonTintList = ColorStateList.valueOf(cPrimary)
        setOnCheckedChangeListener { b, c -> onChange(b, c) }
    }

    private fun onWordToggled(id: String, checked: Boolean, btn: CompoundButton) {
        val cur = GuardSettings.enabledIds(this).toMutableSet()
        if (checked) cur.add(id) else cur.remove(id)
        if (cur.isEmpty()) {
            Toast.makeText(this, "اختر كلمة واحدة على الأقل", Toast.LENGTH_SHORT).show()
            btn.isChecked = true
            return
        }
        GuardSettings.setEnabled(this, cur)
    }

    private fun refresh() {
        val ringing = GuardService.ringing
        val running = GuardService.running
        val dotColor: Int
        when {
            ringing -> {
                dotColor = cRed
                statusTitle.text = "🚨 الرنين شغّال"
                statusSub.text = if (GuardService.voiceStopOk)
                    "قل Stop أو تحقق بالوجه / البصمة" else "تحقق بالوجه أو البصمة لإيقافه"
            }
            running -> {
                dotColor = cGreen
                statusTitle.text = "✅ الحماية تعمل"
                statusSub.text = "أستمع لكلماتك وأحرس الهاتف أثناء الشحن"
            }
            else -> {
                dotColor = cGray
                statusTitle.text = "الحماية متوقفة"
                statusSub.text = "اضغط «تشغيل الحماية» للبدء"
            }
        }
        (dot.background as GradientDrawable).setColor(dotColor)
        btnToggle.text = if (running) "إيقاف الحماية" else "تشغيل الحماية"
        paint(btnToggle, if (running) cRed else cGreen)
        btnStopAlarm.isEnabled = ringing
        paint(btnStopAlarm, if (ringing) cRed else cGray)
    }

    // ---------------- المنطق ----------------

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
