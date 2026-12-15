package com.amarelo.search

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.amarelo.search.databinding.ItemGalleryBinding
import com.amarelo.search.databinding.ItemGalleryHeaderBinding

/**
 * Mosaic grid used by the unified gallery. Day headers span the whole row; file cards
 * have different heights, soft gradients, rounded corners and a subtle pulsing glow.
 * Selection works exactly like the regular list, so bulk share/move/delete keep working.
 */
class GalleryAdapter(
    private val onClick: (UiItem) -> Unit,
    private val onLongClick: (UiItem) -> Unit
) : ListAdapter<GalleryRow, RecyclerView.ViewHolder>(DIFF) {

    var selectionMode: Boolean = false
        private set
    private var selectedKeys: Set<String> = emptySet()

    fun updateSelection(mode: Boolean, keys: Set<String>) {
        selectionMode = mode
        selectedKeys = keys
        notifyItemRangeChanged(0, itemCount)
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
        when (val row = getItem(position)) {
            is GalleryRow.Header -> {
                (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)
                    ?.isFullSpan = true
                (holder as HeaderHolder).bind(row)
            }
            is GalleryRow.Entry -> (holder as EntryHolder).bind(row)
        }
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        when (holder) {
            is HeaderHolder -> {
                (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)
                    ?.isFullSpan = true
            }
            is EntryHolder -> holder.startPulse()
        }
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        if (holder is EntryHolder) holder.stopPulse()
        super.onViewDetachedFromWindow(holder)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is EntryHolder) holder.stopPulse()
        super.onViewRecycled(holder)
    }

    private class HeaderHolder(private val binding: ItemGalleryHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: GalleryRow.Header) {
            binding.headerTitle.text = row.title
            binding.headerSubtitle.text = row.subtitle
        }
    }

    private inner class EntryHolder(private val binding: ItemGalleryBinding) :
        RecyclerView.ViewHolder(binding.root) {

        private var pulseAnimator: ObjectAnimator? = null

        fun startPulse() {
            if (pulseAnimator != null) return
            binding.glow.alpha = 0f
            val seed = bindingAdapterPosition.coerceAtLeast(0) % 5
            pulseAnimator = ObjectAnimator.ofFloat(binding.glow, View.ALPHA, 0.08f, 0.34f).apply {
                duration = 1600L + seed * 180L
                repeatMode = ObjectAnimator.REVERSE
                repeatCount = ObjectAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        }

        fun stopPulse() {
            pulseAnimator?.cancel()
            pulseAnimator = null
            binding.glow.alpha = 0f
        }

        fun bind(row: GalleryRow.Entry) {
            val item = row.item
            val context = binding.root.context
            val selected = selectionMode && selectedKeys.contains(item.key)
            val accent = accentFor(item, context)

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
            binding.icon.setColorFilter(accent)
            binding.thumbFrame.updateLayoutParams {
                height = thumbHeight(item, context)
            }
            binding.thumbFrame.background = mosaicBackground(accent, context)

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

            binding.card.strokeWidth = if (selected) dp(context, 2f) else dp(context, 1f)
            binding.card.strokeColor = if (selected) {
                ContextCompat.getColor(context, R.color.amarelo_dark)
            } else {
                ColorUtils.setAlphaComponent(accent, 0x4D)
            }
            binding.card.cardElevation = dp(context, if (selected) 8f else 4f).toFloat()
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

            binding.card.setOnClickListener { onClick(item) }
            binding.card.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }

        private fun accentFor(item: UiItem, context: android.content.Context): Int {
            return when (item.category) {
                FileCategory.IMAGES -> ContextCompat.getColor(context, R.color.accent_image)
                FileCategory.VIDEOS -> ContextCompat.getColor(context, R.color.accent_video)
                FileCategory.DOCUMENTS -> ContextCompat.getColor(context, R.color.accent_document)
                FileCategory.AUDIO -> ContextCompat.getColor(context, R.color.accent_audio)
                FileCategory.OTHER, null -> ContextCompat.getColor(context, R.color.accent_other)
            }
        }

        /** Varying heights are what turn the grid into a modern mosaic. */
        private fun thumbHeight(item: UiItem, context: Context): Int {
            val seed = (item.key.hashCode() and 0x7fffffff) % 6
            val dp = when (item.category) {
                FileCategory.IMAGES -> when (seed) {
                    0, 3 -> 205
                    1, 4 -> 160
                    else -> 182
                }
                FileCategory.VIDEOS -> when (seed) {
                    0 -> 215
                    1 -> 168
                    else -> 192
                }
                else -> when (seed) {
                    0, 1 -> 150
                    2, 3 -> 128
                    else -> 138
                }
            }
            return (dp * context.resources.displayMetrics.density).toInt()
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

        private fun dp(context: android.content.Context, value: Float): Int =
            (value * context.resources.displayMetrics.density).toInt()
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ENTRY = 1

        val DIFF = object : DiffUtil.ItemCallback<GalleryRow>() {
            override fun areItemsTheSame(oldItem: GalleryRow, newItem: GalleryRow): Boolean =
                oldItem.key == newItem.key

            override fun areContentsTheSame(oldItem: GalleryRow, newItem: GalleryRow): Boolean =
                oldItem == newItem
        }
    }
}
