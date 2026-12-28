package com.phantom.ghostpush

internal data class PreviewPlacement(val scale: Float, val x: Float, val y: Float)

/** Keeps the original viewport aspect ratio and leaves room for live notices. */
internal fun capturePreviewPlacement(
    width: Int,
    height: Int,
    availableBottom: Int,
    density: Float
): PreviewPlacement? {
    if (width <= 0 || height <= 0 || density <= 0f) return null
    val margin = 12f * density
    val bottom = availableBottom.coerceIn(0, height).toFloat()
    val scale = minOf(
        1f,
        104f * density / width,
        132f * density / height,
        (width - margin * 2) / width,
        (bottom - margin * 2) / height
    )
    // When the host is exceptionally small, leave space for notifications instead.
    if (scale <= 0f || width * scale < 32f * density || height * scale < 24f * density) return null
    return PreviewPlacement(scale, margin, bottom - margin - height * scale)
}
