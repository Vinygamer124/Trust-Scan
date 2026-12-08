package com.hiep.trustmarkwm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/** Xem ảnh: chụm 2 ngón để zoom, kéo 1 ngón để dịch ảnh. */
class ZoomView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : View(c, a) {
    var image: Bitmap? = null
        private set
    var onZoomChanged: ((Float) -> Unit)? = null

    private val base = Matrix()
    private val user = Matrix()
    private val total = Matrix()
    private val tmp = RectF()
    private var zoom = 1f
    private val maxZoom = 16f
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private var panning = false
    private val last = PointF()
    private var fx = 0f
    private var fy = 0f

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            fx = d.focusX; fy = d.focusY
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            val nz = (zoom * d.scaleFactor).coerceIn(1f, maxZoom)
            val f = nz / zoom
            zoom = nz
            user.postTranslate(d.focusX - fx, d.focusY - fy)
            fx = d.focusX; fy = d.focusY
            user.postScale(f, f, d.focusX, d.focusY)
            onZoomChanged?.invoke(zoom)
            invalidate()
            return true
        }
    })

    /** Đặt ảnh mới. resetView = false giữ nguyên zoom/vị trí (dùng khi đổi giữa ảnh gốc và ảnh đã nhúng). */
    fun set(b: Bitmap, resetView: Boolean = true) {
        image = b
        if (resetView) fit() else invalidate()
    }

    fun fit() {
        user.reset(); zoom = 1f
        onZoomChanged?.invoke(zoom)
        invalidate()
    }

    private fun refresh(): Boolean {
        val b = image ?: return false
        if (width == 0 || height == 0) return false
        base.setRectToRect(
            RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()),
            RectF(0f, 0f, width.toFloat(), height.toFloat()), Matrix.ScaleToFit.CENTER
        )
        // Giữ ảnh không trôi ra khỏi khung
        total.set(base); total.postConcat(user)
        tmp.set(0f, 0f, b.width.toFloat(), b.height.toFloat()); total.mapRect(tmp)
        var dx = 0f
        var dy = 0f
        if (tmp.width() <= width) dx = width / 2f - tmp.centerX()
        else if (tmp.left > 0) dx = -tmp.left else if (tmp.right < width) dx = width - tmp.right
        if (tmp.height() <= height) dy = height / 2f - tmp.centerY()
        else if (tmp.top > 0) dy = -tmp.top else if (tmp.bottom < height) dy = height - tmp.bottom
        if (dx != 0f || dy != 0f) { user.postTranslate(dx, dy); total.set(base); total.postConcat(user) }
        return true
    }

    override fun onDraw(c: Canvas) {
        val b = image ?: return
        if (refresh()) c.drawBitmap(b, total, bmpPaint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (image == null) return true
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { panning = true; last.set(e.x, e.y) }
            MotionEvent.ACTION_POINTER_DOWN -> panning = false
            MotionEvent.ACTION_POINTER_UP -> {
                // Còn đúng 1 ngón thì tiếp tục kéo từ vị trí ngón đó
                if (e.pointerCount == 2) {
                    val i = if (e.actionIndex == 0) 1 else 0
                    last.set(e.getX(i), e.getY(i)); panning = true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (panning && e.pointerCount == 1 && !scaler.isInProgress) {
                    user.postTranslate(e.x - last.x, e.y - last.y)
                    last.set(e.x, e.y)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> panning = false
        }
        return true
    }
}
