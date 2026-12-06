package com.amarelo.search

import android.content.res.ColorStateList
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.amarelo.search.databinding.ItemEntryBinding

class FileListAdapter(
    private val onClick: (UiItem) -> Unit,
    private val onLongClick: (UiItem) -> Unit
) : ListAdapter<UiItem, FileListAdapter.ViewHolder>(DIFF) {

    var selectionMode: Boolean = false
        private set
    private var selectedKeys: Set<String> = emptySet()

    fun updateSelection(mode: Boolean, keys: Set<String>) {
        selectionMode = mode
        selectedKeys = keys
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemEntryBinding.inflate(
            android.view.LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(private val binding: ItemEntryBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: UiItem) {
            val context = binding.root.context
            val selected = selectionMode && selectedKeys.contains(item.key)
            val accent = accentFor(item, context)

            binding.name.text = item.name
            binding.subtitle.text = item.subtitle
            binding.icon.setImageResource(item.iconRes)
            binding.icon.setColorFilter(accent)
            binding.icon.visibility = View.VISIBLE
            binding.iconBox.backgroundTintList =
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x1F))

            binding.thumb.setImageDrawable(null)
            binding.thumb.visibility = View.GONE
            binding.thumb.tag = null
            val path = item.realPath
            if (path != null && !item.isFolder) {
                val isVideo = item.category == FileCategory.VIDEOS || FileTypes.isVideo(item.name)
                val isImage = !isVideo && FileTypes.isImage(item.name)
                if (isVideo || isImage) {
                    binding.thumb.tag = path
                    val target =
                        (context.resources.displayMetrics.density * 72).toInt().coerceAtLeast(120)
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
                }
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
                    binding.check.setColorFilter(ContextCompat.getColor(context, R.color.ink))
                } else {
                    binding.check.setBackgroundResource(R.drawable.bg_check_empty)
                    binding.check.setImageDrawable(null)
                    binding.check.setColorFilter(null)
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
            if (item.isFolder) return ContextCompat.getColor(context, R.color.accent_folder)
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
        val DIFF = object : DiffUtil.ItemCallback<UiItem>() {
            override fun areItemsTheSame(oldItem: UiItem, newItem: UiItem): Boolean =
                oldItem.key == newItem.key

            override fun areContentsTheSame(oldItem: UiItem, newItem: UiItem): Boolean =
                oldItem == newItem
        }
    }
}
