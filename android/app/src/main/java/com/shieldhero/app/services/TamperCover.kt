package com.shieldhero.app.services

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Full-screen cover drawn over a Settings screen that would weaken ShieldHero, so nothing on it
 * can be tapped while the service backs out to the previous screen.
 *
 * Drawn as an accessibility overlay: it needs no extra permission and is not affected by MIUI's
 * "display pop-up windows while running in the background" restriction, which blocks activity
 * launches on Xiaomi phones. Falls back to a regular "display over other apps" window.
 * Plain Views only (no Compose) so it is light enough for old devices.
 */
class TamperCover(private val service: AccessibilityService) {
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var view: View? = null
    private val hideRunnable = Runnable { hide() }

    val isShowing: Boolean get() = view != null

    /** Shows the cover (or extends it) for [durationMs]. Returns false if no window could be added. */
    fun show(message: String, durationMs: Long = DEFAULT_MS): Boolean {
        handler.removeCallbacks(hideRunnable)
        if (view == null) {
            val v = build(message)
            val added = tryAdd(v, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) ||
                (canDrawOverlays() && tryAdd(v, overlayType()))
            if (!added) return false
            view = v
        }
        handler.postDelayed(hideRunnable, durationMs)
        return true
    }

    fun hide() {
        handler.removeCallbacks(hideRunnable)
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
    }

    private fun canDrawOverlays() = Settings.canDrawOverlays(service)

    @Suppress("DEPRECATION")
    private fun overlayType() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

    private fun tryAdd(v: View, type: Int): Boolean = runCatching {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            // Touchable (eats every tap) but not focusable, so BACK still reaches the screen below.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        )
        lp.gravity = Gravity.TOP or Gravity.START
        wm.addView(v, lp)
        true
    }.getOrDefault(false)

    private fun build(message: String): View {
        fun sp(t: TextView, size: Float) = t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        val title = TextView(service).apply {
            text = "ShieldHero is protected"
            setTextColor(Color.parseColor("#2B2620"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            sp(this, 24f)
        }
        val body = TextView(service).apply {
            text = message
            setTextColor(Color.parseColor("#5C5348"))
            gravity = Gravity.CENTER
            sp(this, 16f)
            setPadding(0, dp(12), 0, 0)
            maxWidth = dp(520) // readable line length on tablets
        }
        return LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F6EFE3"))
            setPadding(dp(32), dp(32), dp(32), dp(32))
            isClickable = true // swallow taps
            addView(TextView(service).apply { text = "🛡"; gravity = Gravity.CENTER; sp(this, 56f) })
            addView(title)
            addView(body)
        }
    }

    private fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()

    companion object {
        const val DEFAULT_MS = 1_800L
    }
}
