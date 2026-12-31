package app.aetherfiles.feature.applock

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat

/**
 * The full-screen notice shown when a locked app is opened. It is a window of its own, drawn over
 * the home screen the app was sent to, and goes away with OK, Back, or when another app is opened.
 */
internal class LockOverlay(private val context: Context) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var root: View? = null
    private var countdown: TextView? = null
    private var lockedUntilMs = 0L

    var blockedPackage: String? = null
        private set

    val isShowing: Boolean get() = root != null

    /** False when the window can't be drawn (the overlay permission was taken away). */
    fun show(packageName: String, appName: String, reason: String, lockedUntilMs: Long, nowMs: Long): Boolean {
        this.lockedUntilMs = lockedUntilMs
        if (root != null && blockedPackage == packageName) {
            tick(nowMs)
            return true
        }
        hide()
        if (!Settings.canDrawOverlays(context)) return false
        val view = build(appName, reason)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "App Lock" }
        return runCatching { windowManager.addView(view, params) }
            .onSuccess {
                root = view
                blockedPackage = packageName
                tick(nowMs)
            }
            .isSuccess
    }

    fun tick(nowMs: Long) {
        val left = lockedUntilMs - nowMs
        if (root != null && left <= 0L) hide() else countdown?.text = clock(left)
    }

    fun hide() {
        root?.let { view -> runCatching { windowManager.removeView(view) } }
        root = null
        countdown = null
        blockedPackage = null
    }

    @SuppressLint("SetTextI18n")
    private fun build(appName: String, reason: String): View {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        column.addView(
            text("$appName is locked", 24f, Color.WHITE, bold = true).apply {
                ViewCompat.setAccessibilityHeading(this, true)
            },
        )
        column.addView(text("$reason It opens again in", 15f, MUTED).apply { setPadding(0, dp(12), 0, dp(8)) })
        countdown = text("", 44f, Color.WHITE, bold = true).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
        column.addView(countdown)
        column.addView(
            Button(context).apply {
                text = context.getString(android.R.string.ok)
                isAllCaps = false
                setTextColor(Color.BLACK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable().apply {
                    cornerRadius = dp(24).toFloat()
                    setColor(Color.WHITE)
                }
                minHeight = dp(48)
                setPadding(dp(40), dp(12), dp(40), dp(12))
                setOnClickListener { hide() }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(32)
            },
        )
        return object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) hide()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(BACKDROP)
            isFocusableInTouchMode = true
            // Touches must not reach the home screen underneath.
            isClickable = true
            addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
    }

    private fun text(value: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        gravity = Gravity.CENTER
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun clock(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) + 999L) / 1000L
        return "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60)
    }

    private companion object {
        val BACKDROP = Color.argb(245, 16, 20, 24)
        val MUTED = Color.argb(200, 255, 255, 255)
    }
}
