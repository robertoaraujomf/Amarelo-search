package com.amarelo.search

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
 * Mosaico usado pela galeria unificada. Os cabeçalhos de data ocupam a linha inteira,
 * enquanto os cartões recebem larguras e alturas variadas de [MosaicLayoutManager], com
 * miniaturas quadradas, verticais e horizontais. Os cartões não têm margem, cantos
 * arredondados, contorno nem sombra: as miniaturas formam um mosaico contínuo.
 *
 * A seleção nunca altera dimensões, margens ou elevação: apenas o fundo e a marca de
 * seleção mudam, então nada se desloca.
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

            // INVISIBLE (em vez de GONE) mantém a miniatura medida no mosaico; assim o
            // bitmap aparece assim que termina de carregar, sem depender de uma nova
            // medição do cartão pelo layout manager customizado.
            binding.thumb.setImageDrawable(null)
            binding.thumb.visibility = View.INVISIBLE
            binding.thumb.tag = null
            binding.icon.visibility = View.VISIBLE
            binding.icon.setColorFilter(accentColor)
            binding.thumbFrame.background = mosaicBackground(accentColor)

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

            // O cartão é retangular e sem contorno/sombra para não abrir espaços entre as
            // miniaturas. A seleção usa apenas o fundo e a marca de seleção.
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
            val snapshot = syncSnapshot
            val state = file?.let { snapshot?.stateFor(it) }
            if (snapshot == null || state == null ||
                state == GooglePhotosSync.State.NOT_APPLICABLE ||
                !snapshot.googlePhotosInstalled ||
                snapshot.connectedAccount == null
            ) {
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
                GooglePhotosSync.State.UNVERIFIED -> {
                    binding.syncBadge.text = "Não verificado"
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

        private fun mosaicBackground(accent: Int): GradientDrawable {
            val start = ColorUtils.blendARGB(accent, Color.WHITE, 0.82f)
            val center = ColorUtils.blendARGB(accent, Color.WHITE, 0.93f)
            return GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(start, center, Color.WHITE)
            )
        }
    }

    companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ENTRY = 1
        const val PAYLOAD_SELECTION = "selection"
        const val PAYLOAD_SYNC = "sync"

        fun aspectRatioFor(row: GalleryRow.Entry): Float {
            val seed = (row.key.hashCode() and 0x7fffffff) % 8
            return when (seed) {
                0 -> 0.72f // vertical
                1 -> 0.86f // vertical
                2 -> 1.0f // square
                3 -> 1.12f // horizontal
                4 -> 1.28f // horizontal
                5 -> 1.42f // horizontal
                6 -> 0.95f // quase quadrado
                else -> 1.20f // horizontal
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
