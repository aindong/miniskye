package dev.miniskye

import android.graphics.PixelFormat
import android.view.WindowManager

/** Covers the whole screen, and leaves every touch outside its touchable region to the app below. */
fun fullScreenOverlay() = WindowManager.LayoutParams(
    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
    PixelFormat.TRANSLUCENT,
).apply {
    fitInsetsTypes = 0
    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE // never pan this window
    title = "MiniSkye"
}
