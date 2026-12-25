package com.music.spotui.ui.components

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Color only. No samples are retained and no view dimensions depend on image content. */
internal fun clipAmbientRgb(pixels: IntArray): Int? {
    var r = 0
    var g = 0
    var b = 0
    var count = 0
    for (pixel in pixels) {
        val red = pixel ushr 16 and 255
        val green = pixel ushr 8 and 255
        val blue = pixel and 255
        if (maxOf(red, green, blue) < 32) continue
        r += red
        g += green
        b += blue
        count++
    }
    if (count == 0) return null
    return (255 shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
}

/** The clip uses TextureView, so the rendered video is part of the window. PixelCopy
 * samples asynchronously, with at most one copy in flight and no per-frame callbacks. */
@Composable
internal fun ClipAmbientSampler(view: View?, onColor: (Color) -> Unit) {
    val window = LocalActivity.current?.window ?: return
    if (view == null) return
    val callback = rememberUpdatedState(onColor)
    LaunchedEffect(view, window) {
        val bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(96)
        val position = IntArray(2)
        val main = Handler(Looper.getMainLooper())
        delay(100)
        while (isActive) {
            if (view.isShown && view.hasWindowFocus() && view.width > 8 && view.height > 8 &&
                view.rootView === window.decorView) {
                view.getLocationInWindow(position)
                val rect = Rect(position[0], position[1], position[0] + view.width, position[1] + view.height)
                if (rect.left >= 0 && rect.top >= 0 && rect.right <= view.rootView.width &&
                    rect.bottom <= view.rootView.height) {
                    val copied = suspendCancellableCoroutine { continuation ->
                        try {
                            PixelCopy.request(window, rect, bitmap, { result ->
                                continuation.resume(result == PixelCopy.SUCCESS)
                            }, main)
                        } catch (_: IllegalArgumentException) {
                            continuation.resume(false) // window detached during a transition
                        }
                    }
                    if (copied) {
                        bitmap.getPixels(pixels, 0, 12, 0, 0, 12, 8)
                        callback.value(clipAmbientRgb(pixels)?.let { Color(it) } ?: Color(0xff171721))
                    }
                }
            }
            delay(240)
        }
    }
}
