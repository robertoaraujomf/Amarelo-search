package com.amarelo.search

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.amarelo.search.databinding.ItemGalleryBinding
import com.amarelo.search.databinding.ItemGalleryHeaderBinding

/**
 * True mosaic grid used by the unified gallery. Date headers span the whole row, while
 * file cards receive variable widths and heights from [MosaicLayoutManager]. Selection
 * never changes a card's dimensions, margins or elevation: only its outline/check overlay
 * changes, so cards stay exactly where they are.
 */
class GalleryAdapter(
    private val onClick: (UiItem) -> Unit,
    private val onLongClick: (UiItem) -> Unit,
    private val onToggleDay: (GalleryRow.Header, Boolean) -> Unit
) : ListAdapter<GalleryRow, RecyclerView.ViewHolder>(DIFF) {

    var selectionMode: Boolean = false
        private set
    private var selectedKeys: Set<String> = emptySet()
    private var syncSnapshot: GooglePhotosSync.Snapshot? = null

    fun isHeaderAt(position: Int): Boolean =
        position in 0 until itemCount && getItemViewType(position) == TYPE_HEADER

    fun aspectRatioAt(position: Int): Float {
        val row = getItem(position) as? GalleryRow.Entry ?: return 1f
        return aspectRatioFor(row)
    }

    fun updateSelection(mode: Boolean, keys: Set<String>) {
        if (selectionMode == mode && selectedKeys == keys) return
        val oldMode = selectionMode
        val oldKeys = selectedKeys
        selectionMode = mode
        selectedKeys = keys
        for (position in 0 until itemCount) {
            when (val row = getItem(position)) {
                is GalleryRow.Header -> {
                    val before = oldMode && row.entryKeys.isNotEmpty() &&
                        row.entryKeys.all { oldKeys.contains(it) }
                    val after = mode && row.entryKeys.isNotEmpty() &&
                        row.entryKeys.all { keys.contains(it) }
                    if (before != after) {
                        notifyItemChanged(position, PAYLOAD_SELECTION)
                    }
                }
                is GalleryRow.Entry -> {
                    val before = oldMode && oldKeys.contains(row.item.key)
                    val after = mode && keys.contains(row.item.key)
                    if (oldMode != mode || before != after) {
                        notifyItemChanged(position, PAYLOAD_SELECTION)
                    }
                }
            }
        }
    }

    fun updateSyncSnapshot(snapshot: GooglePhotosSync.Snapshot?) {
        if (syncSnapshot == snapshot) return
        syncSnapshot = snapshot
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_SYNC)
        }
    }

    override fun getItemViewType(position: Int): Int =
        if (getItem(position) is GalleryRow.Header) TYPE_HEADER else TYPE_ENTRY

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(ItemGalleryHeaderBinding.inflate(inflater, parent, false))
        } else {
            EntryHolder(ItemGalleryBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        bindFull(holder, position)
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isEmpty()) {
            bindFull(holder, position)
            return
        }
        var selection = false
        var sync = false
        for (payload in payloads) {
            if (payload == PAYLOAD_SELECTION) selection = true
            if (payload == PAYLOAD_SYNC) sync = true
        }
        if (!selection && !sync) {
            bindFull(holder, position)
            return
        }
        when (holder) {
            is HeaderHolder -> if (selection) holder.bindSelection()
            is EntryHolder -> {
                if (selection) holder.bindSelection()
                if (sync) holder.bindSync()
            }
        }
    }

    private fun bindFull(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is GalleryRow.Header -> (holder as HeaderHolder).bind(row)
            is GalleryRow.Entry -> (holder as EntryHolder).bind(row)
        }
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        if (holder is EntryHolder) holder.startPulse()
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        if (holder is EntryHolder) holder.stopPulse()
        super.onViewDetachedFromWindow(holder)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is EntryHolder) holder.stopPulse()
        super.onViewRecycled(holder)
    }

    private inner class HeaderHolder(
        private val binding: ItemGalleryHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        private var row: GalleryRow.Header? = null

        fun bind(row: GalleryRow.Header) {
            this.row = row
            binding.headerTitle.text = row.title
            binding.headerSubtitle.text = row.subtitle
            bindSelection()
        }

        fun bindSelection() {
            val header = row ?: return
            val allSelected = selectionMode && header.entryKeys.isNotEmpty() &&
                header.entryKeys.all { selectedKeys.contains(it) }
            binding.headerSelectAll.setOnCheckedChangeListener(null)
            binding.headerSelectAll.isChecked = allSelected
            binding.headerSelectAll.setOnCheckedChangeListener { _, checked ->
                if (header.entryKeys.isNotEmpty()) onToggleDay(header, checked)
            }
        }
    }

    private inner class EntryHolder(
        private val binding: ItemGalleryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundItem: UiItem? = null
        private var accentColor: Int = Color.GRAY
        private var pulseAnimator: ValueAnimator? = null

        init {
            binding.card.setOnClickListener {
                boundItem?.let(onClick)
            }
            binding.card.setOnLongClickListener {
                val item = boundItem
                if (item != null) {
                    onLongClick(item)
                    true
                } else {
                    false
                }
            }
        }

        fun startPulse() {
            if (pulseAnimator != null) return
            val seed = bindingAdapterPosition.coerceAtLeast(0) % 5
            val duration = 850L + seed * 95L
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                this.duration = duration
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { animator ->
                    val fraction = animator.animatedValue as Float
                    binding.glow.alpha = 0.30f + 0.70f * fraction
                    binding.glow.scaleX = 0.84f + 0.30f * fraction
                    binding.glow.scaleY = 0.84f + 0.30f * fraction
                    binding.pulseRing.alpha = 0.12f + 0.88f * fraction
                    binding.pulseRing.scaleX = 0.94f + 0.08f * fraction
                    binding.pulseRing.scaleY = 0.94f + 0.08f * fraction
                }
                start()
            }
        }

        fun stopPulse() {
            pulseAnimator?.cancel()
            pulseAnimator = null
            binding.glow.alpha = 0.40f
            binding.glow.scaleX = 1f
            binding.glow.scaleY = 1f
            binding.pulseRing.alpha = 0.25f
            binding.pulseRing.scaleX = 1f
            binding.pulseRing.scaleY = 1f
        }

        fun bind(row: GalleryRow.Entry) {
            val item = row.item
            boundItem = item
            val context = binding.root.context
            accentColor = accentFor(item, context)

            binding.gName.text = item.name
            binding.gOrigin.text = row.origin
            binding.gMeta.text = buildString {
                if (row.receivedAt > 0L) {
                    append(FileTypes.timeOfDay(row.receivedAt))
                    append(" • ")
                }
                append(FileTypes.formatSize(item.size))
            }

            binding.thumb.setImageDrawable(null)
            binding.thumb.visibility = View.GONE
            binding.thumb.tag = null
            binding.icon.visibility = View.VISIBLE
            binding.icon.setColorFilter(accentColor)
            binding.thumbFrame.background = mosaicBackground(accentColor, context)

            val isVideo = item.category == FileCategory.VIDEOS || FileTypes.isVideo(item.name)
            val isImage = !isVideo && (item.category == FileCategory.IMAGES ||
                FileTypes.isImage(item.name))
            val path = item.realPath
            val gif = path != null && FileTypes.isGif(path, item.name)
            val sticker = path != null && FileTypes.isSticker(path, item.name)
            if (path != null && (isImage || isVideo)) {
                binding.thumb.tag = path
                val target = (context.resources.displayMetrics.density * 220).toInt()
                    .coerceAtLeast(260)
                val onLoaded = { bitmap: android.graphics.Bitmap? ->
                    if (bitmap != null && binding.thumb.tag == path) {
                        binding.thumb.setImageBitmap(bitmap)
                        binding.thumb.visibility = View.VISIBLE
                        binding.icon.visibility = View.GONE
                    }
                }
                if (isVideo) {
                    ThumbnailLoader.loadVideo(path, target, onLoaded)
                } else {
                    ThumbnailLoader.load(path, target, onLoaded)
                }
                if (gif || sticker) {
                    binding.badge.visibility = View.VISIBLE
                    binding.badge.text = if (sticker) "FIGURINHA" else "GIF"
                } else {
                    binding.badge.visibility = View.GONE
                }
            } else {
                val extension = FileTypes.extensionOf(item.name).uppercase()
                binding.badge.visibility = if (extension.isBlank()) View.GONE else View.VISIBLE
                binding.badge.text = extension.take(5)
            }

            bindSelection()
            bindSync()
        }

        fun bindSelection() {
            val item = boundItem ?: return
            val context = binding.root.context
            val selected = selectionMode && selectedKeys.contains(item.key)

            binding.card.strokeColor = if (selected) {
                ContextCompat.getColor(context, R.color.amarelo_dark)
            } else {
                ColorUtils.setAlphaComponent(accentColor, 0x66)
            }
            binding.card.setCardBackgroundColor(
                ContextCompat.getColor(
                    context,
                    if (selected) R.color.amarelo_ghost else R.color.paper
                )
            )

            if (selectionMode) {
                binding.check.visibility = View.VISIBLE
                if (selected) {
                    binding.check.setBackgroundResource(R.drawable.bg_check_selected)
                    binding.check.setImageResource(R.drawable.ic_check)
                    binding.check.setColorFilter(
                        ContextCompat.getColor(context, R.color.ink)
                    )
                } else {
                    binding.check.setBackgroundResource(R.drawable.bg_check_empty)
                    binding.check.setImageDrawable(null)
                    binding.check.setColorFilter(Color.TRANSPARENT)
                }
            } else {
                binding.check.visibility = View.GONE
            }
        }

        fun bindSync() {
            val item = boundItem ?: return
            val context = binding.root.context
            val file = item.file
            val state = file?.let { syncSnapshot?.stateFor(it) }
            if (state == null || state == GooglePhotosSync.State.NOT_APPLICABLE) {
                binding.syncBadge.visibility = View.GONE
                return
            }
            binding.syncBadge.visibility = View.VISIBLE
            when (state) {
                GooglePhotosSync.State.SYNCED -> {
                    binding.syncBadge.text = "Sincronizado"
                    binding.syncBadge.backgroundTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(context, R.color.success)
                    )
                }
                GooglePhotosSync.State.UNSYNCED -> {
                    binding.syncBadge.text = "Não sincronizado"
                    binding.syncBadge.backgroundTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(context, R.color.ink_faint)
                    )
                }
                GooglePhotosSync.State.NOT_APPLICABLE -> {
                    binding.syncBadge.visibility = View.GONE
                }
            }
        }

        private fun accentFor(item: UiItem, context: Context): Int {
            return when (item.category) {
                FileCategory.IMAGES -> ContextCompat.getColor(context, R.color.accent_image)
                FileCategory.VIDEOS -> ContextCompat.getColor(context, R.color.accent_video)
                FileCategory.DOCUMENTS -> ContextCompat.getColor(context, R.color.accent_document)
                FileCategory.AUDIO -> ContextCompat.getColor(context, R.color.accent_audio)
                FileCategory.OTHER, null -> ContextCompat.getColor(context, R.color.accent_other)
            }
        }

        private fun mosaicBackground(accent: Int, context: Context): GradientDrawable {
            val start = ColorUtils.blendARGB(accent, Color.WHITE, 0.82f)
            val center = ColorUtils.blendARGB(accent, Color.WHITE, 0.93f)
            return GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(start, center, Color.WHITE)
            ).apply {
                cornerRadius = dp(context, 16f).toFloat()
            }
        }

        private fun dp(context: Context, value: Float): Int =
            (value * context.resources.displayMetrics.density).toInt()
    }

    companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ENTRY = 1
        const val PAYLOAD_SELECTION = "selection"
        const val PAYLOAD_SYNC = "sync"

        fun aspectRatioFor(row: GalleryRow.Entry): Float {
            val seed = (row.key.hashCode() and 0x7fffffff) % 7
            return when (seed) {
                0 -> 0.68f
                1 -> 0.82f
                2 -> 1.0f
                3 -> 1.12f
                4 -> 1.28f
                5 -> 1.46f
                else -> 0.92f
            }
        }

        private val DIFF = object : DiffUtil.ItemCallback<GalleryRow>() {
            override fun areItemsTheSame(oldItem: GalleryRow, newItem: GalleryRow): Boolean =
                oldItem.key == newItem.key

            override fun areContentsTheSame(oldItem: GalleryRow, newItem: GalleryRow): Boolean =
                oldItem == newItem
        }
    }
}
