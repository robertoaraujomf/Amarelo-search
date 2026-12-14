package com.amarelo.search

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.amarelo.search.databinding.ItemGalleryBinding
import com.amarelo.search.databinding.ItemGalleryHeaderBinding

/**
 * Grid adapter used by the unified gallery. Day headers span the whole row; each file
 * card shows a thumbnail, origin and receipt time. Selection works exactly like the
 * regular list, so bulk share/move/delete keep working.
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
            is GalleryRow.Header -> (holder as HeaderHolder).bind(row)
            is GalleryRow.Entry -> (holder as EntryHolder).bind(row)
        }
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

            val isVideo = item.category == FileCategory.VIDEOS || FileTypes.isVideo(item.name)
            val isImage = !isVideo && (item.category == FileCategory.IMAGES ||
                FileTypes.isImage(item.name))
            val path = item.realPath
            if (path != null && (isImage || isVideo)) {
                binding.thumbFrame.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(context, R.color.cream_dark))
                binding.badge.visibility = View.GONE
                binding.thumb.tag = path
                val target = (context.resources.displayMetrics.density * 150).toInt()
                    .coerceAtLeast(220)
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
            } else {
                binding.thumbFrame.backgroundTintList =
                    ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x16))
                val extension = FileTypes.extensionOf(item.name).uppercase()
                binding.badge.visibility = if (extension.isBlank()) View.GONE else View.VISIBLE
                binding.badge.text = extension.take(5)
            }

            binding.card.strokeWidth = if (selected) dp(context, 2f) else dp(context, 1f)
            binding.card.strokeColor = ContextCompat.getColor(
                context,
                if (selected) R.color.amarelo_dark else R.color.line
            )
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
