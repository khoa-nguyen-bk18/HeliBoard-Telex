// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.viettelex

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.viettelex.keyboard.MapKeyboardGeometry
import com.viettelex.keyboard.TouchTelemetryRecorder
import com.viettelex.keyboard.TouchTelemetrySnapshot
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.MainKeyboardView
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Live visual diagnostic overlay for [MainKeyboardView]:
 * - Cached coarse Voronoi hitbox grid (8px) + boundary lines + 50% core deadzones
 * - Recent touch samples (green = core, amber = boundary, cyan = L1-snapped) + drift vectors
 * - Compact HUD pill showing composing state, core/boundary %, L2 rescues, and L/R thumb offsets
 */
object TouchDebugOverlay {
    private const val GRID_STEP = 8
    private const val CORE_RATIO = 0.50f

    val recorder = TouchTelemetryRecorder(maxSamples = 24, coreRatio = CORE_RATIO)

    private var viewRef: WeakReference<MainKeyboardView>? = null

    @Volatile
    private var cachedGeometry: MapKeyboardGeometry? = null

    @Volatile
    private var overlayVersion: Long = 0L

    private var cachedBitmap: Bitmap? = null
    private var cachedKeyboardRef: WeakReference<Keyboard>? = null
    private var cachedWidth = 0
    private var cachedHeight = 0
    private var cachedCorrX = 0
    private var cachedCorrY = 0
    private var cachedVersion = -1L

    private val fillPaint = Paint().apply { style = Paint.Style.FILL }
    private val borderPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(150, 255, 255, 255)
    }
    private val coreBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(115, 255, 255, 255)
        pathEffect = DashPathEffect(floatArrayOf(6f, 4f), 0f)
    }
    private val centerCrossPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(140, 255, 255, 255)
    }
    private val visualDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(110, 180, 180, 180)
    }
    private val emaOffsetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.argb(200, 224, 64, 251)
    }
    private val emaDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(220, 224, 64, 251)
    }
    private val vectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val touchDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(185, 16, 18, 24)
    }
    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.MONOSPACE
    }
    private val hudRect = RectF()

    private val letterColors: IntArray = IntArray(26) { idx ->
        val hue = ((idx * 137.508f) % 360f)
        val rgb = Color.HSVToColor(floatArrayOf(hue, 0.72f, 0.92f))
        Color.argb(44, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
    }

    @JvmStatic
    fun isEnabled(): Boolean = VietTelexSettings.current?.debugTouchOverlay == true

    @JvmStatic
    fun onSettingChanged(enabled: Boolean) {
        if (!enabled) {
            synchronized(this) {
                cachedBitmap?.recycle()
                cachedBitmap = null
                cachedKeyboardRef = null
                cachedVersion = -1L
            }
            recorder.reset()
        }
        viewRef?.get()?.postInvalidate()
    }

    @JvmStatic
    fun invalidateVoronoi() {
        overlayVersion++
        viewRef?.get()?.postInvalidate()
    }

    @JvmStatic
    fun onLetterTouch(
        pressedChar: Char,
        touchX: Float,
        touchY: Float,
        rawKeystrokes: String,
        composed: String,
        geometricChar: Char = pressedChar,
    ) {
        if (!isEnabled()) return
        val key = cachedGeometry?.getKey(pressedChar)
        recorder.recordLetterTouch(
            pressedChar = pressedChar,
            geometricChar = geometricChar,
            touchX = touchX,
            touchY = touchY,
            key = key,
            rawKeystrokes = rawKeystrokes,
            composed = composed,
        )
        viewRef?.get()?.postInvalidate()
    }

    @JvmStatic
    fun onComposingChanged(rawKeystrokes: String, composed: String) {
        if (!isEnabled()) return
        recorder.updateComposing(rawKeystrokes, composed)
        viewRef?.get()?.postInvalidate()
    }

    @JvmStatic
    fun onBoundaryCommit(
        rawTyped: String,
        composedBeforeL2: String,
        finalCommitted: String,
        layer2Rescued: Boolean,
    ) {
        if (!isEnabled()) return
        recorder.recordBoundary(rawTyped, composedBeforeL2, finalCommitted, layer2Rescued)
        viewRef?.get()?.postInvalidate()
    }

    @JvmStatic
    fun markLastBoundaryLayer2Rescue(finalCommitted: String) {
        if (!isEnabled()) return
        recorder.markLastBoundaryLayer2Rescue(finalCommitted)
        viewRef?.get()?.postInvalidate()
    }

    @JvmStatic
    fun draw(
        view: MainKeyboardView,
        canvas: Canvas,
        keyboard: Keyboard?,
        keyDetector: KeyDetector?,
    ) {
        if (!isEnabled() || keyboard == null || keyDetector == null) return
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return

        viewRef = WeakReference(view)
        cachedGeometry = HeliBoardKeyboardGeometry.from(keyboard)

        val corrX = keyDetector.getTouchX(0)
        val corrY = keyDetector.getTouchY(0)

        val voronoiBmp = ensureVoronoiBitmap(view, keyboard, keyDetector, w, h, corrX, corrY)
        canvas.drawBitmap(voronoiBmp, 0f, 0f, null)

        val snap = recorder.snapshot()
        drawTouchSamples(view, canvas, snap, corrX, corrY)
        drawHud(view, canvas, snap, w)
    }

    @Synchronized
    private fun ensureVoronoiBitmap(
        view: MainKeyboardView,
        keyboard: Keyboard,
        keyDetector: KeyDetector,
        w: Int,
        h: Int,
        corrX: Int,
        corrY: Int,
    ): Bitmap {
        val emaProfile = AdaptiveTouchController.activeProfileFor(keyboard)
        val ver = overlayVersion + (emaProfile?.version ?: 0L) * 31L
        val existing = cachedBitmap
        if (existing != null && !existing.isRecycled &&
            cachedKeyboardRef?.get() === keyboard &&
            cachedWidth == w && cachedHeight == h &&
            cachedCorrX == corrX && cachedCorrY == corrY &&
            cachedVersion == ver
        ) {
            return existing
        }

        existing?.recycle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val cols = (w + GRID_STEP - 1) / GRID_STEP
        val rows = (h + GRID_STEP - 1) / GRID_STEP
        val codes = IntArray(cols * rows)

        try {
            DynamicTapzoneController.isSamplingForOverlay = true
            for (r in 0 until rows) {
                val cy = r * GRID_STEP + GRID_STEP / 2
                for (col in 0 until cols) {
                    val cx = col * GRID_STEP + GRID_STEP / 2
                    val hit: Key? = keyDetector.detectHitKey(cx, cy)
                    val code = hit?.code ?: -1
                    codes[r * cols + col] = code
                    val lc = toLowerAsciiLetter(code)
                    if (lc != null) {
                        fillPaint.color = letterColors[lc - 'a']
                        val x0 = (col * GRID_STEP).toFloat()
                        val y0 = (r * GRID_STEP).toFloat()
                        c.drawRect(x0, y0, minOf(x0 + GRID_STEP, w.toFloat()), minOf(y0 + GRID_STEP, h.toFloat()), fillPaint)
                    }
                }
            }
        } finally {
            DynamicTapzoneController.isSamplingForOverlay = false
        }

        // Draw Voronoi boundaries between adjacent cells with different key codes
        for (r in 0 until rows) {
            val y0 = (r * GRID_STEP).toFloat()
            val y1 = minOf(y0 + GRID_STEP, h.toFloat())
            for (col in 0 until cols) {
                val idx = r * cols + col
                val code = codes[idx]
                val x0 = (col * GRID_STEP).toFloat()
                val x1 = minOf(x0 + GRID_STEP, w.toFloat())
                if (col + 1 < cols) {
                    val rightCode = codes[idx + 1]
                    if (code != rightCode && (toLowerAsciiLetter(code) != null || toLowerAsciiLetter(rightCode) != null)) {
                        c.drawLine(x1, y0, x1, y1, borderPaint)
                    }
                }
                if (r + 1 < rows) {
                    val downCode = codes[idx + cols]
                    if (code != downCode && (toLowerAsciiLetter(code) != null || toLowerAsciiLetter(downCode) != null)) {
                        c.drawLine(x0, y1, x1, y1, borderPaint)
                    }
                }
            }
        }

        // Draw 50% Core Deadzone + detector-aligned center crosshair + visual center dot (+ EMA offset if active)
        val padL = view.paddingLeft.toFloat()
        val padT = view.paddingTop.toFloat()
        for (key in keyboard.sortedKeys) {
            val lc = toLowerAsciiLetter(key.code) ?: continue
            val detCenterX = key.x + key.width / 2f - corrX
            val detCenterY = key.y + key.height / 2f - corrY
            val halfCoreW = key.width * CORE_RATIO * 0.5f
            val halfCoreH = key.height * CORE_RATIO * 0.5f
            c.drawRect(
                detCenterX - halfCoreW,
                detCenterY - halfCoreH,
                detCenterX + halfCoreW,
                detCenterY + halfCoreH,
                coreBoxPaint,
            )
            c.drawLine(detCenterX - 5f, detCenterY, detCenterX + 5f, detCenterY, centerCrossPaint)
            c.drawLine(detCenterX, detCenterY - 5f, detCenterX, detCenterY + 5f, centerCrossPaint)

            val visCenterX = key.x + key.width / 2f + padL
            val visCenterY = key.y + key.height / 2f + padT
            c.drawCircle(visCenterX, visCenterY, 2.5f, visualDotPaint)

            if (emaProfile != null && emaProfile.hasLearnedOffsets()) {
                val offX = emaProfile.getOffsetX(lc) * key.width
                val offY = emaProfile.getOffsetY(lc) * key.height
                if (offX != 0f || offY != 0f) {
                    c.drawLine(detCenterX, detCenterY, detCenterX + offX, detCenterY + offY, emaOffsetPaint)
                    c.drawCircle(detCenterX + offX, detCenterY + offY, 3.5f, emaDotPaint)
                }
            }
        }

        cachedBitmap = bmp
        cachedKeyboardRef = WeakReference(keyboard)
        cachedWidth = w
        cachedHeight = h
        cachedCorrX = corrX
        cachedCorrY = corrY
        cachedVersion = ver
        return bmp
    }

    private fun drawTouchSamples(
        view: MainKeyboardView,
        canvas: Canvas,
        snap: TouchTelemetrySnapshot,
        corrX: Int,
        corrY: Int,
    ) {
        val samples = snap.samples
        if (samples.isEmpty()) return
        val geom = cachedGeometry
        val radius = maxOf(5.5f, view.width * 0.0055f)
        val n = samples.size
        for (i in 0 until n) {
            val s = samples[i]
            val ageAlpha = (90 + (165 * (i + 1)) / n).coerceIn(90, 255)
            val tx = s.touchX - corrX
            val ty = s.touchY - corrY

            val baseColor = when {
                s.snapped -> Color.rgb(0, 229, 255)     // Cyan: L1 snapped
                s.inCore -> Color.rgb(0, 230, 118)      // Green: Core hit
                else -> Color.rgb(255, 196, 0)          // Amber: Boundary hit
            }
            val colorWithAlpha = Color.argb(ageAlpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))

            val key = geom?.getKey(s.pressedChar)
            if (key != null) {
                vectorPaint.color = Color.argb((ageAlpha * 0.7f).toInt(), Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
                canvas.drawLine(key.centerX - corrX, key.centerY - corrY, tx, ty, vectorPaint)
            }
            touchDotPaint.color = colorWithAlpha
            canvas.drawCircle(tx, ty, radius, touchDotPaint)
        }
    }

    private fun drawHud(
        view: MainKeyboardView,
        canvas: Canvas,
        snap: TouchTelemetrySnapshot,
        viewWidth: Int,
    ) {
        val textSize = maxOf(18f, viewWidth * 0.023f)
        hudTextPaint.textSize = textSize
        val corePct = if (snap.totalTaps > 0) (snap.coreHits * 100) / snap.totalTaps else 0
        val bndPct = if (snap.totalTaps > 0) (snap.boundaryHits * 100) / snap.totalTaps else 0

        val line1 = "raw:${snap.currentRaw.ifEmpty { "-" }}→${snap.currentComposed.ifEmpty { "-" }} | core:${corePct}% bnd:${bndPct}% L1:${snap.snappedHits} L2:${snap.layer2Rescues}"
        val lb = snap.lastBoundary
        val tail = if (lb != null && lb.layer2Rescued) {
            "| L2:${lb.rawTyped}→${lb.finalCommitted}"
        } else {
            val last = snap.samples.lastOrNull()
            if (last != null) "| last:${last.pressedChar}(${fmt(last.dxNorm)},${fmt(last.dyNorm)})" else ""
        }
        val line2 = "L:(${fmt(snap.leftMeanDxNorm)},${fmt(snap.leftMeanDyNorm)}) R:(${fmt(snap.rightMeanDxNorm)},${fmt(snap.rightMeanDyNorm)}) $tail"

        val padX = textSize * 0.55f
        val padY = textSize * 0.4f
        val lineH = textSize * 1.25f
        val maxTextW = maxOf(hudTextPaint.measureText(line1), hudTextPaint.measureText(line2))
        val margin = maxOf(6f, view.paddingLeft.toFloat())
        val top = maxOf(4f, view.paddingTop.toFloat() * 0.5f)
        hudRect.set(margin, top, margin + maxTextW + padX * 2f, top + lineH * 2f + padY * 1.5f)
        canvas.drawRoundRect(hudRect, 8f, 8f, hudBgPaint)
        canvas.drawText(line1, hudRect.left + padX, hudRect.top + padY + textSize * 0.9f, hudTextPaint)
        canvas.drawText(line2, hudRect.left + padX, hudRect.top + padY + lineH + textSize * 0.9f, hudTextPaint)
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%+.2f", v)

    private fun toLowerAsciiLetter(code: Int): Char? = when (code) {
        in 'a'.code..'z'.code -> code.toChar()
        in 'A'.code..'Z'.code -> (code + 32).toChar()
        else -> null
    }
}
