package com.amarelo.search

import android.content.res.Resources
import android.view.View
import androidx.recyclerview.widget.RecyclerView

/**
 * Mosaico justificado usado pela galeria.
 *
 * Os cabeçalhos de data ocupam a linha inteira. Os arquivos são distribuídos em colunas de
 * larguras diferentes, com miniaturas quadradas, verticais e horizontais. Em cada grupo de
 * data o layout preenche as colunas e alinha a base dos cartões, sem buracos entre eles.
 * Alguns cartões recebem destaque ocupando duas colunas.
 *
 * A geometria depende apenas da posição/chave do cartão e da largura disponível, nunca do
 * estado de seleção. Assim, selecionar um arquivo não move nenhum cartão.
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
    private var prefixBottom: IntArray = IntArray(0)
    private var totalHeight = 0
    private var layoutWidth = -1
    private var structureDirty = true
    private var contentDirty = false
    private var scrollOffset = 0
    private var pendingScrollPosition = RecyclerView.NO_POSITION
    private var pendingScrollOffset = 0
    private val density: Float = Resources.getSystem().displayMetrics.density

    /** Área reservada para nome/origem/tamanho abaixo da miniatura. */
    private val labelHeight: Int = (58f * density).toInt().coerceAtLeast(1)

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
        // Atualizações de conteúdo (seleção, selo de sincronização) mantêm a geometria,
        // mas os holders ainda precisam receber os payloads.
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
            prefixBottom = IntArray(0)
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
            prefixBottom = buildPrefixBottom(placements)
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

        // Remede os cartões já anexados também: a miniatura muda de INVISIBLE para
        // VISIBLE quando o bitmap chega e precisa de uma nova medição interna.
        for ((position, view) in attached) {
            val placement = placements.getOrNull(position) ?: continue
            measureAndLayout(view, placement)
        }

        var position = firstVisibleIndex(contentTop)
        while (position < placements.size && placements[position].top < contentBottom) {
            if (!attached.containsKey(position)) {
                val placement = placements[position]
                val view = recycler.getViewForPosition(position)
                addView(view)
                measureAndLayout(view, placement)
                attached[position] = view
            }
            position++
        }
    }

    private fun measureAndLayout(view: View, placement: Placement) {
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
    }

    /**
     * Os fundos dos cartões podem não ser monotônicos no mosaico. A busca usa o maior fundo
     * acumulado até cada posição para não pular cartões que começam acima da tela.
     */
    private fun firstVisibleIndex(contentTop: Int): Int {
        if (prefixBottom.isEmpty()) return 0
        var low = 0
        var high = prefixBottom.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (prefixBottom[mid] <= contentTop) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        return low
    }

    private fun buildPrefixBottom(source: Array<Placement>): IntArray {
        val prefix = IntArray(source.size)
        var max = 0
        for (index in source.indices) {
            max = maxOf(max, source[index].bottom)
            prefix[index] = max
        }
        return prefix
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

            var sectionEnd = position
            while (sectionEnd < count && !isHeader(sectionEnd)) sectionEnd++
            placeSection(
                result,
                position,
                sectionEnd,
                availableWidth,
                columnLeft,
                columnRight,
                columnBottom
            )
            position = sectionEnd
        }
        @Suppress("UNCHECKED_CAST")
        return result as Array<Placement>
    }

    /**
     * Coloca um grupo de data inteiro. Grupos pequenos usam colunas iguais (ou uma imagem
     * em largura total). Grupos maiores usam o mosaico com colunas de larguras diferentes e
     * um cartão em destaque. No fim, a base de todas as colunas é alinhada.
     */
    private fun placeSection(
        result: Array<Placement?>,
        start: Int,
        end: Int,
        availableWidth: Int,
        columnLeft: IntArray,
        columnRight: IntArray,
        columnBottom: IntArray
    ) {
        val size = end - start
        if (size <= 0) return
        val columnCount = columnLeft.size
        val sectionTop = columnBottom.maxOrNull() ?: 0
        for (index in 0 until columnCount) columnBottom[index] = sectionTop

        if (size < columnCount) {
            placeSmallSection(result, start, size, availableWidth, sectionTop, columnBottom)
            return
        }

        val lastInColumn = IntArray(columnCount) { -1 }
        var next = start

        // Destaca um cartão por grupo quando há arquivos suficientes para preencher as
        // demais colunas sem deixar buracos.
        val useFeatured = size >= columnCount + 2
        if (useFeatured) {
            val spanStart = if ((start % 2) == 0) 0 else columnCount - 2
            val spanEnd = spanStart + 1
            val left = columnLeft[spanStart]
            val right = columnRight[spanEnd]
            val ratio = 1.22f + ((start % 3) * 0.08f)
            val height = cardHeight(right - left, ratio)
            result[start] = Placement(left, sectionTop, right, sectionTop + height)
            lastInColumn[spanStart] = start
            lastInColumn[spanEnd] = start
            for (index in spanStart..spanEnd) {
                columnBottom[index] = sectionTop + height
            }
            next = start + 1
        }

        for (position in next until end) {
            var chosen = 0
            for (index in 1 until columnCount) {
                if (columnBottom[index] < columnBottom[chosen]) chosen = index
            }
            val width = (columnRight[chosen] - columnLeft[chosen]).coerceAtLeast(1)
            val ratio = aspectRatio(position).coerceIn(0.70f, 1.45f)
            val height = cardHeight(width, ratio)
            val cardTop = columnBottom[chosen]
            result[position] = Placement(
                columnLeft[chosen],
                cardTop,
                columnRight[chosen],
                cardTop + height
            )
            columnBottom[chosen] = cardTop + height
            lastInColumn[chosen] = position
        }

        // Preenche a diferença de altura entre as colunas esticando o último cartão de cada
        // coluna mais curta. Assim o grupo termina reto, sem espaços vazios antes da
        // próxima data.
        val maxBottom = columnBottom.maxOrNull() ?: sectionTop
        for (index in 0 until columnCount) {
            if (columnBottom[index] >= maxBottom) continue
            val last = lastInColumn[index]
            if (last >= 0) {
                val placement = result[last] ?: continue
                result[last] = placement.copy(bottom = maxBottom)
            }
        }
        for (index in 0 until columnCount) columnBottom[index] = maxBottom
    }

    /**
     * Grupos com menos arquivos do que colunas: uma imagem ocupa a largura toda; duas ou
     * três dividem a largura e recebem alturas alinhadas, formando retângulos horizontais e
     * verticais sem colunas vazias.
     */
    private fun placeSmallSection(
        result: Array<Placement?>,
        start: Int,
        size: Int,
        availableWidth: Int,
        sectionTop: Int,
        columnBottom: IntArray
    ) {
        val activeWeights = when (size) {
            1 -> floatArrayOf(1f)
            2 -> floatArrayOf(0.58f, 0.42f)
            3 -> floatArrayOf(0.36f, 0.30f, 0.34f)
            else -> FloatArray(size) { 1f }
        }
        val weightSum = activeWeights.sum()
        val lefts = IntArray(size)
        val rights = IntArray(size)
        var x = 0f
        for (index in 0 until size) {
            lefts[index] = x.toInt()
            x += availableWidth * activeWeights[index] / weightSum
            rights[index] =
                if (index == size - 1) availableWidth else x.toInt()
        }
        val targetThumb = when (size) {
            1 -> availableWidth / 1.55f
            2 -> availableWidth * 0.52f
            else -> availableWidth * 0.42f
        }
        val height = (targetThumb.toInt() + labelHeight).coerceAtLeast(labelHeight + 1)
        val bottom = sectionTop + height
        for (index in 0 until size) {
            result[start + index] = Placement(
                lefts[index],
                sectionTop,
                rights[index],
                bottom
            )
        }
        for (index in columnBottom.indices) columnBottom[index] = bottom
    }

    private fun cardHeight(width: Int, ratio: Float): Int {
        val thumbHeight = (width / ratio).toInt().coerceAtLeast(1)
        return thumbHeight + labelHeight
    }
}
