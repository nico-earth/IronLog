package app.ironlog.ui.components

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.zIndex

/**
 * Small drag-to-reorder column for short lists (routine exercises, program days), so we don't need a
 * third-party dependency. Apply the provided handle modifier to the drag handle icon: dragging it past
 * half of a neighbour's height moves the item.
 */
@Composable
fun <T> ReorderableColumn(
    items: List<T>,
    keyOf: (T) -> Any,
    onMove: (from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (index: Int, item: T, handle: Modifier, dragging: Boolean) -> Unit,
) {
    var draggingKey by remember { mutableStateOf<Any?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableStateMapOf<Any, Int>() }
    val currentItems by rememberUpdatedState(items)
    val currentOnMove by rememberUpdatedState(onMove)

    fun dragBy(k: Any, dy: Float) {
        offset += dy
        val list = currentItems
        val idx = list.indexOfFirst { keyOf(it) == k }
        if (idx < 0) return
        if (offset > 0 && idx < list.lastIndex) {
            val h = heights[keyOf(list[idx + 1])] ?: return
            if (offset > h / 2f) {
                currentOnMove(idx, idx + 1)
                offset -= h
            }
        } else if (offset < 0 && idx > 0) {
            val h = heights[keyOf(list[idx - 1])] ?: return
            if (-offset > h / 2f) {
                currentOnMove(idx, idx - 1)
                offset += h
            }
        }
    }

    Column(modifier) {
        items.forEachIndexed { index, item ->
            val k = keyOf(item)
            key(k) {
                val dragging = draggingKey == k
                val handle = Modifier.pointerInput(k) {
                    detectDragGestures(
                        onDragStart = {
                            draggingKey = k
                            offset = 0f
                        },
                        onDragEnd = {
                            draggingKey = null
                            offset = 0f
                        },
                        onDragCancel = {
                            draggingKey = null
                            offset = 0f
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            dragBy(k, amount.y)
                        },
                    )
                }
                Box(
                    Modifier
                        .onSizeChanged { heights[k] = it.height }
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer { translationY = if (dragging) offset else 0f },
                ) {
                    content(index, item, handle, dragging)
                }
            }
        }
    }
}

fun <T> List<T>.moved(from: Int, to: Int): List<T> {
    if (from == to || from !in indices || to !in indices) return this
    val m = toMutableList()
    m.add(to, m.removeAt(from))
    return m
}
