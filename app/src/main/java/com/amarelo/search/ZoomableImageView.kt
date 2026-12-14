package com.amarelo.search

import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.abs

/**
 * Minimal pinch-to-zoom image view used by the internal viewer. It avoids extra
 * dependencies and keeps the picture inside the screen while zoomed.
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private var scale = 1f
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                scale = (scale * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
                applyScale()
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                scale = if (scale > MIN_SCALE + 0.1f) MIN_SCALE else 2.5f
                if (scale == MIN_SCALE) {
                    translationX = 0f
                    translationY = 0f
                }
                applyScale()
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.FIT_CENTER
        isClickable = true
    }

    fun resetZoom() {
        scale = MIN_SCALE
        translationX = 0f
        translationY = 0f
        applyScale()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                if (scale > MIN_SCALE) parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (scale > MIN_SCALE && !scaleDetector.isInProgress) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    translationX += dx
                    translationY += dy
                    clampTranslation()
                }
                lastTouchX = event.x
                lastTouchY = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        clampTranslation()
    }

    private fun applyScale() {
        scaleX = scale
        scaleY = scale
        clampTranslation()
    }

    private fun clampTranslation() {
        val maxX = (width * (scale - 1f)) / 2f
        val maxY = (height * (scale - 1f)) / 2f
        if (maxX <= 0f) translationX = 0f else translationX = translationX.coerceIn(-maxX, maxX)
        if (maxY <= 0f) translationY = 0f else translationY = translationY.coerceIn(-maxY, maxY)
        if (abs(translationX) < 0.5f) translationX = 0f
        if (abs(translationY) < 0.5f) translationY = 0f
    }

    private companion object {
        const val MIN_SCALE = 1f
        const val MAX_SCALE = 5f
    }
}
