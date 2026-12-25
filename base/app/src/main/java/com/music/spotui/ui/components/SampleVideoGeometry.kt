package com.music.spotui.ui.components

/** Fitted video bounds in the same unit as the container passed to [fitContain]. */
data class SampleVideoFit(val width: Float, val height: Float)

/**
 * Pure geometry for the Samples video surface: display aspect from ExoPlayer's coded size and
 * `pixelWidthHeightRatio`, then a contain fit (full width when possible, never cropped/stretched).
 */
object SampleVideoGeometry {
    fun aspectRatio(width: Int, height: Int, pixelWidthHeightRatio: Float): Float? {
        if (width <= 0 || height <= 0) return null
        if (!pixelWidthHeightRatio.isFinite() || pixelWidthHeightRatio <= 0f) return null
        return width * pixelWidthHeightRatio / height
    }

    fun fitContain(maxWidth: Float, maxHeight: Float, aspectRatio: Float): SampleVideoFit {
        if (!maxWidth.isFinite() || !maxHeight.isFinite() || maxWidth <= 0f || maxHeight <= 0f) {
            return SampleVideoFit(0f, 0f)
        }
        val safeAspect = if (aspectRatio.isFinite() && aspectRatio > 0f) aspectRatio else 16f / 9f
        val widthByWidth = maxWidth
        val heightByWidth = maxWidth / safeAspect
        return if (heightByWidth <= maxHeight) {
            SampleVideoFit(widthByWidth, heightByWidth)
        } else {
            SampleVideoFit(maxHeight * safeAspect, maxHeight)
        }
    }
}
