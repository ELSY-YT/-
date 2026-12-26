package com.jarvis.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.provider.Settings
import android.view.View

/**
 * 7.5/7.6: Jarvis' avatar: a glowing atom-like core with tilted orbits, drawn on a Canvas.
 * Pure looks: it only reads the state it is given. Animates at ~30 fps only while attached and visible;
 * static when the system «remove animations» is on or in the compact (game) variant.
 */
class OrbView(ctx: Context, private val still: Boolean) : View(ctx) {
    enum class Mode { IDLE, LISTEN, THINK, SPEAK }

    var mode = Mode.IDLE
        set(v) { if (field != v) { field = v; invalidate() } }
    /** 0..1 microphone level when the recognizer gives one; -1 = unknown (soft pulse instead). */
    var level = -1f

    private val reduce = runCatching {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)
    private val animate get() = !still && !reduce
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val oval = RectF()
    private val acc = Color.parseColor("#4FD2FF")
    private var lastW = 0
    private var glowShader: Shader? = null
    private var coreShader: Shader? = null
    private var rimShader: Shader? = null

    private fun shaders(w: Float, h: Float) {
        val cx = w / 2; val cy = h / 2; val r = minOf(w, h) / 2
        glowShader = RadialGradient(cx, cy, r, intArrayOf(Color.argb(150, 79, 210, 255), Color.argb(40, 79, 210, 255), Color.TRANSPARENT), floatArrayOf(0.25f, 0.6f, 1f), Shader.TileMode.CLAMP)
        coreShader = RadialGradient(cx - r * 0.12f, cy - r * 0.14f, r * 0.42f,
            intArrayOf(Color.WHITE, Color.parseColor("#C8F6FF"), acc, Color.parseColor("#0B4A72")), floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP)
        rimShader = RadialGradient(cx, cy + r * 0.1f, r * 0.62f,
            intArrayOf(Color.parseColor("#0B3550"), Color.parseColor("#06182A"), Color.parseColor("#2A3A4C")), floatArrayOf(0f, 0.8f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        if (width != lastW || glowShader == null) { shaders(w, h); lastW = width }
        val cx = w / 2; val cy = h / 2; val r = minOf(w, h) / 2
        val t = if (animate) SystemClock.uptimeMillis() / 1000f else 0f
        val breath = when {
            !animate -> 0.5f
            mode == Mode.LISTEN && level >= 0 -> level.coerceIn(0f, 1f)
            mode == Mode.LISTEN -> 0.5f + 0.5f * kotlin.math.sin(t * 6f)
            mode == Mode.SPEAK -> 0.5f + 0.5f * kotlin.math.sin(t * 9f)
            else -> 0.5f + 0.5f * kotlin.math.sin(t * 1.6f)
        }
        // glow (breathes)
        p.shader = glowShader; p.alpha = (140 + 115 * breath).toInt()
        c.drawCircle(cx, cy, r, p); p.alpha = 255
        // 7.6: atom-like core: three tilted orbits with electrons (no metal rim, no segments)
        val spin = if (mode == Mode.THINK && animate) t * 160f else if (animate) t * 18f else 0f
        ring.strokeWidth = r * 0.035f; ring.color = acc
        val rx = r * 0.78f; val ry = r * 0.26f
        for (k in 0 until 3) {
            c.save(); c.rotate(-30f + k * 60f + spin * 0.15f, cx, cy)
            ring.alpha = 170
            oval.set(cx - rx, cy - ry, cx + rx, cy + ry); c.drawOval(oval, ring)
            val a = Math.toRadians((spin * (1.6f + k * 0.4f) + k * 120f).toDouble())
            val ex = cx + rx * kotlin.math.cos(a).toFloat(); val ey = cy + ry * kotlin.math.sin(a).toFloat()
            p.color = acc; p.alpha = 90; c.drawCircle(ex, ey, r * 0.09f, p)
            p.color = Color.WHITE; p.alpha = 255; c.drawCircle(ex, ey, r * 0.04f, p)
            c.restore()
        }
        // speaking: a wave of light running outward
        if (mode == Mode.SPEAK && animate) {
            val k = (t * 1.4f) % 1f
            ring.strokeWidth = r * 0.04f; ring.alpha = (180 * (1 - k)).toInt()
            c.drawCircle(cx, cy, r * (0.4f + 0.5f * k), ring)
        }
        // the core: a lit sphere, a little larger with the voice
        val cr = r * (0.36f + 0.05f * breath)
        p.shader = coreShader; c.drawCircle(cx, cy, cr, p); p.shader = null
        // specular highlight
        p.color = Color.WHITE; p.alpha = 190
        oval.set(cx - cr * 0.55f, cy - cr * 0.7f, cx + cr * 0.05f, cy - cr * 0.3f)
        c.drawOval(oval, p); p.alpha = 255
        if (animate && isShown) postInvalidateDelayed(33)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate()
    }
}
