package com.amarelo.search

import android.content.res.Resources
import android.view.View
import androidx.recyclerview.widget.RecyclerView

/**
 * Masonry mosaic layout manager.
 *
 * Date headers always span the full width. File cards are distributed across columns of
 * different widths using a deterministic aspect ratio per card, so both the width and the
 * height (length) of every frame vary. Card geometry depends only on the card key and the
 * RecyclerView width, never on the selection state, which guarantees that cards do not
 * jump when selected.
 */
class MosaicLayoutManager(
    private val isHeader: (Int) -> Boolean,
    private val aspectRatio: (Int) -> Float
) : RecyclerView.LayoutManager() {

    private data class Placement(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    private var placements: Array<Placement> = emptyArray()
    private var totalHeight = 0
    private var layoutWidth = -1
    private var structureDirty = true
    private var contentDirty = false
    private var scrollOffset = 0
    private var pendingScrollPosition = RecyclerView.NO_POSITION
    private var pendingScrollOffset = 0
    private val density: Float = Resources.getSystem().displayMetrics.density

    override fun generateDefaultLayoutParams(): RecyclerView.LayoutParams =
        RecyclerView.LayoutParams(
            RecyclerView.LayoutParams.MATCH_PARENT,
            RecyclerView.LayoutParams.WRAP_CONTENT
        )

    override fun canScrollVertically(): Boolean = true

    override fun scrollToPosition(position: Int) {
        if (position < 0 || position >= itemCount) return
        pendingScrollPosition = position
        pendingScrollOffset = 0
        requestLayout()
    }

    override fun onItemsChanged(recyclerView: RecyclerView) {
        structureDirty = true
    }

    override fun onItemsAdded(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) {
        structureDirty = true
    }

    override fun onItemsRemoved(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) {
        structureDirty = true
    }

    override fun onItemsMoved(
        recyclerView: RecyclerView,
        from: Int,
        to: Int,
        itemCount: Int
    ) {
        structureDirty = true
    }

    override fun onItemsUpdated(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) {
        // Content-only updates (selection, sync badge) keep the exact same geometry,
        // but the affected holders still need to receive their payloads.
        contentDirty = true
    }

    override fun onItemsUpdated(
        recyclerView: RecyclerView,
        positionStart: Int,
        itemCount: Int,
        payload: Any?
    ) {
        contentDirty = true
    }

    override fun onAdapterChanged(
        oldAdapter: RecyclerView.Adapter<*>?,
        newAdapter: RecyclerView.Adapter<*>?
    ) {
        structureDirty = true
    }

    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        if (itemCount == 0) {
            removeAndRecycleAllViews(recycler)
            placements = emptyArray()
            totalHeight = 0
            scrollOffset = 0
            layoutWidth = -1
            return
        }
        val availableWidth = width - paddingLeft - paddingRight
        if (availableWidth <= 0) {
            removeAndRecycleAllViews(recycler)
            return
        }
        val needsRebuild =
            structureDirty || layoutWidth != availableWidth || placements.size != itemCount
        if (needsRebuild) {
            placements = buildPlacements(availableWidth)
            totalHeight = placements.maxOfOrNull { it.bottom } ?: 0
            layoutWidth = availableWidth
            structureDirty = false
        }
        val hadPendingScroll = pendingScrollPosition != RecyclerView.NO_POSITION
        if (hadPendingScroll) {
            val target = pendingScrollPosition.coerceIn(0, itemCount - 1)
            scrollOffset = placements[target].top - pendingScrollOffset
            pendingScrollPosition = RecyclerView.NO_POSITION
        }
        val maxScroll = maxScroll()
        scrollOffset = scrollOffset.coerceIn(0, maxScroll)
        val shouldDetach = needsRebuild || hadPendingScroll || contentDirty || childCount == 0
        contentDirty = false
        if (shouldDetach) {
            detachAndScrapAttachedViews(recycler)
        }
        fillVisible(recycler)
    }

    override fun scrollVerticallyBy(dy: Int, recycler: RecyclerView.Recycler, state: RecyclerView.State): Int {
        if (placements.isEmpty() || itemCount == 0) return 0
        val max = maxScroll()
        val target = (scrollOffset + dy).coerceIn(0, max)
        val consumed = target - scrollOffset
        if (consumed == 0) return 0
        scrollOffset = target
        offsetChildrenVertical(-consumed)
        fillVisible(recycler)
        return consumed
    }

    override fun computeVerticalScrollRange(state: RecyclerView.State): Int =
        totalHeight.coerceAtLeast(1)

    override fun computeVerticalScrollExtent(state: RecyclerView.State): Int =
        (height - paddingTop - paddingBottom).coerceAtLeast(1)

    override fun computeVerticalScrollOffset(state: RecyclerView.State): Int = scrollOffset

    private fun maxScroll(): Int =
        (totalHeight + paddingTop + paddingBottom - height).coerceAtLeast(0)

    private fun fillVisible(recycler: RecyclerView.Recycler) {
        if (placements.isEmpty()) return
        val visibleHeight = (height - paddingTop - paddingBottom).coerceAtLeast(1)
        val contentTop = scrollOffset
        val contentBottom = scrollOffset + visibleHeight

        val attached = HashMap<Int, View>()
        for (i in 0 until childCount) {
            val child = getChildAt(i) ?: continue
            val position = getPosition(child)
            if (position == RecyclerView.NO_POSITION) {
                removeAndRecycleView(child, recycler)
                continue
            }
            attached[position] = child
        }

        for (position in attached.keys.toList()) {
            val view = attached[position] ?: continue
            val placement = placements.getOrNull(position)
            if (placement == null || placement.bottom <= contentTop || placement.top >= contentBottom) {
                attached.remove(position)
                removeAndRecycleView(view, recycler)
            }
        }

        var position = firstVisibleIndex(contentTop)
        while (position < placements.size && placements[position].top < contentBottom) {
            if (!attached.containsKey(position)) {
                val placement = placements[position]
                val view = recycler.getViewForPosition(position)
                addView(view)
                val lp = view.layoutParams as RecyclerView.LayoutParams
                val childWidth = (placement.width - lp.leftMargin - lp.rightMargin).coerceAtLeast(0)
                val childHeight = (placement.height - lp.topMargin - lp.bottomMargin).coerceAtLeast(0)
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(childWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(childHeight, View.MeasureSpec.EXACTLY)
                )
                layoutDecoratedWithMargins(
                    view,
                    placement.left + paddingLeft,
                    placement.top - scrollOffset + paddingTop,
                    placement.right + paddingLeft,
                    placement.bottom - scrollOffset + paddingTop
                )
                attached[position] = view
            }
            position++
        }
    }

    private fun firstVisibleIndex(contentTop: Int): Int {
        var low = 0
        var high = placements.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (placements[mid].bottom <= contentTop) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        return low
    }

    private fun buildPlacements(availableWidth: Int): Array<Placement> {
        val count = itemCount
        val result = arrayOfNulls<Placement>(count)
        val headerHeight = (70f * density).toInt().coerceAtLeast(1)
        val columnCount: Int
        val weights: FloatArray
        when {
            availableWidth >= (720f * density).toInt() -> {
                columnCount = 4
                weights = floatArrayOf(1.12f, 0.88f, 1.04f, 0.94f)
            }
            availableWidth >= (300f * density).toInt() -> {
                columnCount = 3
                weights = floatArrayOf(1.10f, 0.86f, 1.04f)
            }
            else -> {
                columnCount = 2
                weights = floatArrayOf(1.12f, 0.88f)
            }
        }
        val weightSum = weights.sum()
        val columnLeft = IntArray(columnCount)
        val columnRight = IntArray(columnCount)
        var x = 0f
        for (index in 0 until columnCount) {
            columnLeft[index] = x.toInt()
            x += availableWidth * weights[index] / weightSum
            columnRight[index] =
                if (index == columnCount - 1) availableWidth else x.toInt()
        }
        val columnBottom = IntArray(columnCount)
        var position = 0
        while (position < count) {
            if (isHeader(position)) {
                val headerTop = columnBottom.maxOrNull() ?: 0
                result[position] = Placement(
                    0,
                    headerTop,
                    availableWidth,
                    headerTop + headerHeight
                )
                val nextTop = headerTop + headerHeight
                for (index in 0 until columnCount) columnBottom[index] = nextTop
                position++
                continue
            }
            // Masonry placement: every card goes to the currently shortest column.
            // Columns have different widths and every card has its own aspect ratio,
            // so cards vary in both width and height (length).
            var chosen = 0
            for (index in 1 until columnCount) {
                if (columnBottom[index] < columnBottom[chosen]) chosen = index
            }
            val width = (columnRight[chosen] - columnLeft[chosen]).coerceAtLeast(1)
            val ratio = aspectRatio(position).coerceIn(0.68f, 1.48f)
            val height = (width / ratio).toInt().coerceAtLeast(1)
            val cardTop = columnBottom[chosen]
            result[position] = Placement(
                columnLeft[chosen],
                cardTop,
                columnRight[chosen],
                cardTop + height
            )
            columnBottom[chosen] = cardTop + height
            position++
        }
        @Suppress("UNCHECKED_CAST")
        return result as Array<Placement>
    }
}
