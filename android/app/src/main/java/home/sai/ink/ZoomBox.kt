package home.sai.ink

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View

/**
 * Notewise "zoom box" (writing window): a magnified strip docked at the bottom of the screen that
 * mirrors a movable target rectangle on the page (NoteCanvas.zoomBoxRect, drawn there as an outline).
 * Touches on the strip are mapped into that rectangle and forwarded into the canvas's normal pen
 * pipeline (NoteCanvas.injectPenEvent) as ordinary stylus MotionEvents. The rectangle auto-advances
 * right as the pen nears the strip's right edge, wrapping to the next line down when it would run
 * off the page.
 */
class ZoomStrip(ctx: Context, private val canvas: NoteCanvas) : View(ctx) {
    var rect = RectF(40f, 40f, 340f, 110f)   // 300 x 70 page units: a comfortable single-line window
        set(v) { field = v; canvas.zoomBoxRect = v; invalidate() }
    private val bg = Paint().apply { color = 0xFF1B1B1B.toInt() }

    init { canvas.zoomBoxRect = rect }   // pushes the initial rect to the canvas outline too

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
        canvas.renderRegion(c, rect, RectF(0f, 0f, width.toFloat(), height.toFloat()))
    }

    // ---- forwarding: strip-local touch -> the rect's world position -> the canvas's own screen space
    private var penId = -1; private var downTime = 0L
    private fun toWorld(lx: Float, ly: Float) = floatArrayOf(rect.left + lx / width * rect.width(), rect.top + ly / height * rect.height())

    private fun forward(action: Int, lx: Float, ly: Float, time: Long) {
        val w = toWorld(lx, ly); val s = canvas.worldToScreen(w[0], w[1])
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = s[0]; y = s[1]; pressure = 1f; size = 1f })
        val ev = MotionEvent.obtain(downTime, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        try { canvas.injectPenEvent(ev) } finally { ev.recycle() }
    }

    /** Shift the target rect a full width to the right; wrap to the next line if that would run off the page. */
    private fun advance(lx: Float, ly: Float, time: Long) {
        var l = rect.right; var t = rect.top
        if (l + rect.width() > PAGE_W - 20f) { l = 20f; t += rect.height() }
        forward(MotionEvent.ACTION_UP, lx, ly, time)           // lift the stroke in the old window
        rect = RectF(l, t, l + rect.width(), t + rect.height())
        downTime = time
        forward(MotionEvent.ACTION_DOWN, lx, ly, time)          // and pick it back up in the new one
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val idx = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (penId != -1) return true
                penId = e.getPointerId(idx); downTime = e.eventTime
                forward(MotionEvent.ACTION_DOWN, e.getX(idx), e.getY(idx), e.eventTime)
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(penId); if (i < 0) return true
                val x = e.getX(i); val y = e.getY(i)
                if (x > width - EDGE_MARGIN * resources.displayMetrics.density) advance(x, y, e.eventTime)
                else forward(MotionEvent.ACTION_MOVE, x, y, e.eventTime)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                if (e.getPointerId(idx) != penId) return true
                forward(MotionEvent.ACTION_UP, e.getX(idx), e.getY(idx), e.eventTime); penId = -1
            }
        }
        return true
    }

    companion object { private const val EDGE_MARGIN = 24f }
}
