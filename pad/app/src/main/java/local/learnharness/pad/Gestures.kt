package local.learnharness.pad

import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.hypot

// Taps wait for the last finger to lift. Movement beyond touch slop permanently
// disqualifies a tap, even if the fingers return to their initial positions.
class Gestures(private val board: InkBoard) {
    private val slop = ViewConfiguration.get(board.context).scaledTouchSlop
    private var started = 0L
    private var fingers = 0
    private var blocked = true
    private var moved = false
    private val down = mutableMapOf<Int, Dot>()
    private val menu = Runnable {
        if (fingers == 1 && !blocked && !moved && board.options.quick && board.capture == null) {
            board.panel = Panel.QUICK
            cancel()
        }
    }
    fun cancel() {
        board.removeCallbacks(menu)
        if (moved) board.saveCamera()
        blocked = true
        moved = false
        down.clear()
    }

    fun onEvent(e: MotionEvent) {
        // Only a fresh DOWN after unlocking may start another finger gesture.
        if (board.gesturesLocked) return
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            cancel()
            started = e.eventTime
            blocked = false
            fingers = 0
            board.postDelayed(menu, ViewConfiguration.getLongPressTimeout().toLong())
        }
        if (blocked) return
        if (e.pointerCount > 3 || (0 until e.pointerCount).any { e.getToolType(it) != MotionEvent.TOOL_TYPE_FINGER }) {
            cancel()
            return
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (e.pointerCount > 1) board.removeCallbacks(menu)
            fingers = maxOf(fingers, e.pointerCount)
            val i = e.actionIndex
            down[e.getPointerId(i)] = Dot(e.getX(i), e.getY(i))
        }
        val previous = (0 until e.pointerCount).map { down[e.getPointerId(it)] ?: return }
        if (previous.indices.any { hypot(previous[it].x-e.getX(it),previous[it].y-e.getY(it)) > slop }) {
            moved = true
            board.removeCallbacks(menu)
        }
        if (moved && action == MotionEvent.ACTION_MOVE && fingers == 2 && e.pointerCount == 2) {
            board.pan(previous[0], previous[1], Dot(e.x,e.y), Dot(e.getX(1),e.getY(1)))
            down[e.getPointerId(0)] = Dot(e.x,e.y)
            down[e.getPointerId(1)] = Dot(e.getX(1),e.getY(1))
        }
        if (action == MotionEvent.ACTION_UP) {
            if (board.capture == null && !moved && e.eventTime-started < 310) {
                if (fingers == 2 && board.options.undo) board.undo()
                if (fingers == 3 && board.options.redo) board.redo()
            }
            cancel()
        }
    }
}
