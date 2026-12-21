package com.shieldhero.app.services

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import com.shieldhero.app.domain.BuiltInLists

/**
 * Small touch-eating shields laid exactly over the quick-settings / Control Center tiles that turn
 * on an extreme battery saver (Xiaomi "Ultra battery saver" and the like). Only those tiles are
 * covered, so Wi-Fi, torch and the rest of the panel keep working.
 *
 * A tile can switch the mode on with one tap, faster than reacting to the click, so the shield must
 * already be in place: it is placed as soon as the panel draws the tile and follows it while the
 * panel opens, scrolls or is edited. Accessibility overlays sit above the notification shade.
 */
class TileShield(private val service: AccessibilityService, private val guarded: () -> Boolean) {
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val shields = mutableListOf<Pair<View, Rect>>()
    private var scanQueued = false

    private val scanRunnable = Runnable { scanQueued = false; scan() }

    // While a shield is up, look again often: the panel animates and scrolls without always sending events.
    private val followRunnable = object : Runnable {
        override fun run() {
            if (shields.isEmpty()) return
            scan()
            if (shields.isNotEmpty()) handler.postDelayed(this, FOLLOW_MS)
        }
    }

    /** Called for every event from the shade / Control Center. */
    fun requestScan() {
        if (scanQueued) return
        scanQueued = true
        handler.postDelayed(scanRunnable, SCAN_DEBOUNCE_MS)
    }

    fun hideAll() {
        handler.removeCallbacks(followRunnable)
        shields.forEach { (v, _) -> runCatching { wm.removeViewImmediate(v) } }
        shields.clear()
    }

    private fun scan() {
        if (!guarded()) { hideAll(); return }
        val rects = runCatching { findTileBounds() }.getOrDefault(emptyList())
        if (rects == shields.map { it.second }) return
        hideAll()
        rects.forEach { r -> add(r)?.let { shields += it to r } }
        if (shields.isNotEmpty()) handler.postDelayed(followRunnable, FOLLOW_MS)
    }

    /** Screen bounds of every visible extreme-saver tile in the system windows (shade, Control Center). */
    private fun findTileBounds(): List<Rect> {
        val out = mutableListOf<Rect>()
        val roots = service.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM || it.root?.packageName?.toString() in SHADE_PACKAGES }
            .mapNotNull { it.root }
        for (root in roots) collect(root, out, 0)
        return out.distinct()
    }

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<Rect>, depth: Int) {
        if (depth > 40 || out.size >= 4) return
        val label = ((node.text ?: "").toString() + " " + (node.contentDescription ?: "")).lowercase().replace(Regex("\\s+"), " ")
        if (BuiltInLists.ultraSaverCues.any { label.contains(it) } && node.isVisibleToUser) {
            // Cover the whole tile: the nearest clickable ancestor (the label alone is often not the tap target).
            var target: AccessibilityNodeInfo = node
            var p: AccessibilityNodeInfo? = node
            var steps = 0
            while (p != null && steps < 4) {
                if (p.isClickable || p.isLongClickable) { target = p; break }
                p = p.parent
                steps++
            }
            val r = Rect().also { target.getBoundsInScreen(it) }
            if (!r.isEmpty && r.width() < service.resources.displayMetrics.widthPixels) { out += r; return }
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, out, depth + 1) }
    }

    private fun add(r: Rect): View? = runCatching {
        val v = TextView(service).apply {
            text = "🔒"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC2B2620"))
                cornerRadius = 16f * service.resources.displayMetrics.density
            }
            isClickable = true // swallow taps
            isLongClickable = true // and long presses (they open the saver's settings page)
            setOnLongClickListener { true }
            contentDescription = "Locked by ShieldHero"
        }
        val lp = WindowManager.LayoutParams(
            r.width(), r.height(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = r.left
        lp.y = r.top
        wm.addView(v, lp)
        v
    }.getOrNull()

    companion object {
        /** AOSP SystemUI, plus MIUI 12.5+ / HyperOS, whose Control Center is a separate plugin package. */
        val SHADE_PACKAGES = setOf("com.android.systemui", "miui.systemui.plugin")
        private const val SCAN_DEBOUNCE_MS = 40L
        private const val FOLLOW_MS = 250L
    }
}
