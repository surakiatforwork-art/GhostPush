package com.phantom.ghostpush

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import com.google.android.material.button.MaterialButton

/**
 * Visual feedback only. The caller retains ownership of capture and gallery writes.
 * The temporary image is attached only to the existing capture viewport.
 */
internal class CaptureMotionController(
    private val frame: FrameLayout,
    private val flash: View,
    private val button: MaterialButton,
    private val alertStack: View
) {
    private val density = frame.resources.displayMetrics.density
    private val idleLabel = button.text
    private val idleIcon = button.icon
    private val idleBackground = button.backgroundTintList
    private val idleText = button.textColors
    private val idleIconTint = button.iconTint
    private var idleClickable = true
    private var busy = false
    private var disposed = false
    private var preview: ImageView? = null
    private var settled = false
    private var fading = false
    private var hidePreview: Runnable? = null
    private val restoreButton = Runnable { if (!busy && !disposed) resetButton() }
    private val reposition = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (settled && !fading) adjustPlacement()
    }
    private val easing = PathInterpolator(0.2f, 0f, 0f, 1f)

    init {
        alertStack.addOnLayoutChangeListener(reposition)
        frame.addOnLayoutChangeListener(reposition)
    }

    fun begin(): Boolean {
        if (disposed || busy) return false
        idleClickable = button.isClickable
        busy = true
        clearPreview()
        button.removeCallbacks(restoreButton)
        resetButton()
        button.isClickable = false
        button.text = frame.context.getString(R.string.capture_working)
        if (ValueAnimator.areAnimatorsEnabled()) {
            button.animate().scaleX(0.92f).scaleY(0.92f).setDuration(75L)
                .withEndAction {
                    if (!disposed && busy) button.animate().scaleX(1f).scaleY(1f)
                        .setDuration(130L).setInterpolator(easing).start()
                }.start()
            flash.animate().cancel()
            flash.alpha = 0.64f
            flash.visibility = View.VISIBLE
            flash.animate().alpha(0f).setDuration(170L)
                .withEndAction { flash.visibility = View.GONE }.start()
        }
        return true
    }

    /** Called only after a successful gallery write. */
    fun success(bitmap: Bitmap, showPreview: Boolean) {
        if (disposed || !busy) return
        busy = false
        resetButton()
        button.text = frame.context.getString(R.string.capture_done)
        button.setIconResource(R.drawable.ic_capture_check)
        button.backgroundTintList = ColorStateList.valueOf(Color.rgb(21, 128, 61))
        button.setTextColor(Color.WHITE)
        button.iconTint = ColorStateList.valueOf(Color.WHITE)
        button.postDelayed(restoreButton, 1500L)
        if (showPreview && !bitmap.isRecycled) {
            runCatching { showSnapshot(bitmap) }.onFailure { clearPreview() }
        }
    }

    fun failure() {
        if (disposed) return
        busy = false
        clearPreview()
        resetButton()
    }

    private fun resetButton() {
        button.animate().cancel()
        button.scaleX = 1f
        button.scaleY = 1f
        button.text = idleLabel
        button.icon = idleIcon
        button.backgroundTintList = idleBackground
        button.setTextColor(idleText)
        button.iconTint = idleIconTint
        button.isClickable = idleClickable
    }

    private fun placement(): PreviewPlacement? {
        if (frame.width <= 0 || frame.height <= 0) return null
        val frameLocation = IntArray(2)
        val alertLocation = IntArray(2)
        frame.getLocationInWindow(frameLocation)
        alertStack.getLocationInWindow(alertLocation)
        val available = if (alertStack.height > 0 && alertStack.isShown) {
            (alertLocation[1] - frameLocation[1]).coerceIn(0, frame.height)
        } else frame.height
        return capturePreviewPlacement(frame.width, frame.height, available, density)
    }

    private fun showSnapshot(bitmap: Bitmap) {
        clearPreview()
        if (placement() == null) return
        val image = ImageView(frame.context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(bitmap)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 9f * density
                setStroke((density + 0.5f).toInt().coerceAtLeast(1), Color.rgb(147, 180, 255))
            }
            clipToOutline = true
            elevation = 5f * density
            pivotX = 0f
            pivotY = 0f
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        preview = image
        frame.addView(image)
        image.post {
            if (disposed || preview !== image) return@post
            val target = placement()
            if (target == null) {
                clearPreview()
                return@post
            }
            if (ValueAnimator.areAnimatorsEnabled()) {
                image.animate().scaleX(target.scale).scaleY(target.scale)
                    .translationX(target.x).translationY(target.y)
                    .setDuration(320L).setInterpolator(easing)
                    .withEndAction { finishShrink(image) }.start()
            } else {
                image.scaleX = target.scale
                image.scaleY = target.scale
                image.translationX = target.x
                image.translationY = target.y
                finishShrink(image)
            }
        }
    }

    private fun finishShrink(image: ImageView) {
        if (disposed || preview !== image) return
        settled = true
        adjustPlacement()
        val hide = Runnable {
            if (preview === image && !disposed) {
                fading = true
                image.animate().alpha(0f).setDuration(180L)
                    .withEndAction { if (preview === image) clearPreview() }.start()
            }
        }
        hidePreview = hide
        frame.postDelayed(hide, 1500L)
    }

    private fun adjustPlacement() {
        val image = preview ?: return
        val target = placement() ?: run { clearPreview(); return }
        if (ValueAnimator.areAnimatorsEnabled()) {
            image.animate().scaleX(target.scale).scaleY(target.scale)
                .translationX(target.x).translationY(target.y)
                .setDuration(150L).setInterpolator(easing).start()
        } else {
            image.scaleX = target.scale
            image.scaleY = target.scale
            image.translationX = target.x
            image.translationY = target.y
        }
    }

    fun clearPreview() {
        hidePreview?.let { frame.removeCallbacks(it) }
        hidePreview = null
        val image = preview
        preview = null
        settled = false
        fading = false
        image?.let {
            it.animate().cancel()
            it.setImageDrawable(null)
            frame.removeView(it)
        }
    }

    fun dispose() {
        disposed = true
        button.removeCallbacks(restoreButton)
        button.animate().cancel()
        flash.animate().cancel()
        flash.visibility = View.GONE
        clearPreview()
        alertStack.removeOnLayoutChangeListener(reposition)
        frame.removeOnLayoutChangeListener(reposition)
    }
}
