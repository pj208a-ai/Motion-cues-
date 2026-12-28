// SPDX-FileCopyrightText: 2026 David Ventura
// SPDX-License-Identifier: GPL-3.0-only

package dev.davidv.motionsickness.motion

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import dev.davidv.motionsickness.settings.CueMode
import dev.davidv.motionsickness.settings.DotColor

data class WindowRect(val x: Int, val y: Int, val width: Int, val height: Int)

/**
 * Overlay windows needed for [mode]. Edges mode uses four narrow strips so the center of the
 * screen remains free for apps which reject touches under overlays.
 */
fun overlayWindowRects(mode: CueMode, screen: ScreenSize): List<WindowRect> {
    val w = screen.width
    val h = screen.height
    return when (mode) {
        CueMode.Uniform, CueMode.Focus -> listOf(WindowRect(0, 0, w, h))
        CueMode.Edges -> {
            val band = screen.edgeBandPx
            listOf(
                WindowRect(0, 0, w, band),
                WindowRect(0, h - band, w, band),
                WindowRect(0, band, band, h - 2 * band),
                WindowRect(w - band, band, band, h - 2 * band),
            )
        }
    }
}

/**
 * Draws an independent cue field on every active Android display. A display-specific window
 * context is important here: using the service's ordinary WindowManager always places the
 * overlay on the default display, even when the device has a second built-in screen.
 */
class CueOverlay(private val context: Context) {

    private data class DisplayLayer(
        val display: Display,
        val windowContext: Context,
        val windowManager: WindowManager,
        val field: CueField,
        val dots: DotLayout,
        var screen: ScreenSize,
        var rotation: DisplayRotation,
        var views: List<CueOverlayView> = emptyList(),
    )

    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val painter = DotPainter()
    private val layers = LinkedHashMap<Int, DisplayLayer>()

    private var mode = CueMode.Uniform
    private var deviceMotion = MotionVector.ZERO
    private var shown = false
    private var lastFrameNs = 0L

    fun setMotion(motion: MotionVector) {
        deviceMotion = motion
    }

    fun setDotColor(color: DotColor) {
        painter.dotColor = color
    }

    fun setMode(newMode: CueMode) {
        if (newMode == mode) return
        mode = newMode
        if (shown) layers.values.forEach(::rebuildWindows)
    }

    fun show() {
        if (shown) return
        shown = true
        rebuildDisplays()
        displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    fun hide() {
        if (!shown) return
        shown = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        displayManager.unregisterDisplayListener(displayListener)
        layers.values.forEach(::removeWindows)
        layers.clear()
    }

    private val frameCallback: Choreographer.FrameCallback = Choreographer.FrameCallback { frameTimeNanos: Long ->
        if (!shown) return@FrameCallback
        val dt = if (lastFrameNs == 0L) 1f / 60f
        else ((frameTimeNanos - lastFrameNs) / 1e9f).coerceIn(0.001f, 0.1f)
        lastFrameNs = frameTimeNanos

        layers.values.forEach { layer ->
            layer.field.step(deviceMotion.inDisplayFrame(layer.rotation), dt)
            layer.field.layout(layer.screen, mode, layer.dots)
            layer.views.forEach { it.invalidate() }
        }
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (shown) rebuildDisplays()
        }

        override fun onDisplayRemoved(displayId: Int) {
            layers.remove(displayId)?.let(::removeWindows)
        }

        override fun onDisplayChanged(displayId: Int) {
            val display = displayManager.getDisplay(displayId) ?: return
            val layer = layers[displayId]
            if (layer == null) {
                if (shown) rebuildDisplays()
                return
            }
            val newScreen = readScreenSize(display)
            val newRotation = DisplayRotation.fromSurfaceRotation(display.rotation)
            if (newScreen != layer.screen || newRotation != layer.rotation) {
                layer.screen = newScreen
                layer.rotation = newRotation
                rebuildWindows(layer)
            }
        }
    }

    private fun rebuildDisplays() {
        val activeDisplays = displayManager.displays
            .filter { it.isValid && it.state != Display.STATE_OFF }
        val activeIds = activeDisplays.mapTo(mutableSetOf()) { it.displayId }

        layers.keys.filter { it !in activeIds }.toList().forEach { id ->
            layers.remove(id)?.let(::removeWindows)
        }

        activeDisplays.forEach { display ->
            val existing = layers[display.displayId]
            if (existing == null) {
                createLayer(display)?.let { layer ->
                    layers[display.displayId] = layer
                    rebuildWindows(layer)
                }
            } else {
                val size = readScreenSize(display)
                val rotation = DisplayRotation.fromSurfaceRotation(display.rotation)
                if (size != existing.screen || rotation != existing.rotation) {
                    existing.screen = size
                    existing.rotation = rotation
                    rebuildWindows(existing)
                }
            }
        }
    }

    private fun createLayer(display: Display): DisplayLayer? {
        return try {
            val displayContext = context.createDisplayContext(display)
            val overlayContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                displayContext.createWindowContext(
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    null,
                )
            } else {
                displayContext
            }
            val windowManager = overlayContext.getSystemService(WindowManager::class.java)
                ?: return null
            DisplayLayer(
                display = display,
                windowContext = overlayContext,
                windowManager = windowManager,
                field = CueField(overlayContext.resources.displayMetrics.density),
                dots = DotLayout(CueField.PARTICLE_COUNT),
                screen = readScreenSize(display),
                rotation = DisplayRotation.fromSurfaceRotation(display.rotation),
            )
        } catch (_: RuntimeException) {
            // Some OEM private displays do not permit application overlay windows. Keep the
            // other displays working rather than failing the entire cue service.
            null
        }
    }

    private fun rebuildWindows(layer: DisplayLayer) {
        removeWindows(layer)
        val created = mutableListOf<CueOverlayView>()
        try {
            overlayWindowRects(mode, layer.screen).forEach { rect ->
                val view = CueOverlayView(layer.windowContext, layer.dots, painter)
                layer.windowManager.addView(view, windowParams(rect))
                created += view
            }
            layer.views = created
        } catch (_: RuntimeException) {
            created.forEach { view ->
                try { layer.windowManager.removeView(view) } catch (_: RuntimeException) {}
            }
            layer.views = emptyList()
        }
    }

    private fun removeWindows(layer: DisplayLayer) {
        layer.views.forEach { view ->
            try { layer.windowManager.removeView(view) } catch (_: RuntimeException) {}
        }
        layer.views = emptyList()
    }

    @Suppress("DEPRECATION")
    private fun readScreenSize(display: Display): ScreenSize {
        val point = Point()
        display.getRealSize(point)
        return ScreenSize(point.x, point.y)
    }

    private fun windowParams(rect: WindowRect) = WindowManager.LayoutParams(
        rect.width,
        rect.height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = rect.x
        y = rect.y
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Below the obscured-touch rejection threshold on Android 12+.
            alpha = 0.79f
        }
    }
}
