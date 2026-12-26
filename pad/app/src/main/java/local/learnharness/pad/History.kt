package local.learnharness.pad

// IDs also define paint order. Undoing an erasure must restore the old stacking.
data class Edit<T>(val added: Map<Long, T> = emptyMap(), val removed: Map<Long, T> = emptyMap()) {
    fun reverse() = Edit(removed, added)
}

class History<T>(initial: Map<Long, T> = emptyMap()) {
    private val items = initial.toSortedMap()
    val visible: Map<Long, T> get() = items
    fun after(id:Long):Map<Long,T> = items.tailMap(id+1)
    private val past = ArrayDeque<Edit<T>>()
    private val future = ArrayDeque<Edit<T>>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun edit(change: Edit<T>): Edit<T> {
        future.clear()
        if (past.size == 100) past.removeFirst()
        past.addLast(change)
        return applyChange(change)
    }

    fun undo(): Edit<T>? = past.removeLastOrNull()?.let {
        future.addLast(it)
        applyChange(it.reverse())
    }

    fun redo(): Edit<T>? = future.removeLastOrNull()?.let {
        past.addLast(it)
        applyChange(it)
    }

    private fun applyChange(change: Edit<T>): Edit<T> {
        change.removed.keys.forEach(items::remove)
        items.putAll(change.added)
        return change
    }
}

internal fun figureCamera(width:Float,height:Float,left:Float,top:Float,w:Float,h:Float,leaveRoom:Boolean):Camera {
    val available=height-32f
    val maxHeight=if(leaveRoom)minOf(available,maxOf(available*.56f,200f)) else available
    val scale=minOf((width-32f)/w,maxHeight/h).coerceIn(.25f,1.6f)
    return Camera(scale,(width-w*scale)/2-left*scale,16f-top*scale)
}

data class Camera(val scale: Float = 1f, val dx: Float = 0f, val dy: Float = 0f) {
    // dy is relative to the canvas. Keep the same point under the pen when the
    // question, feedback or tool strips change the canvas origin in the window.
    fun reanchor(oldTop: Float, newTop: Float) = copy(dy = dy + (oldTop - newTop))

    // A large reader opening above the paper changes the viewport, not the
    // draft. Moving by that entire height could put the first lines offscreen.
    fun fitReader(oldTop:Float,newTop:Float,question:Boolean):Camera =
        if(question && kotlin.math.abs(oldTop-newTop)>=140f) this else reanchor(oldTop,newTop)

    fun gesture(fromX: Float, fromY: Float, toX: Float, toY: Float, factor: Float): Camera {
        val next = (scale * factor).coerceIn(0.25f, 5f)
        return Camera(next, toX - (fromX - dx) * next / scale, toY - (fromY - dy) * next / scale)
    }
}
