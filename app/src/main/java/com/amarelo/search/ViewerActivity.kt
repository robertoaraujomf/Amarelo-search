package com.amarelo.search

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import com.amarelo.search.databinding.ActivityViewerBinding
import java.io.File
import java.util.Locale

/**
 * In-process viewer for photos, videos, audio, PDF and text. Formats that Android itself
 * cannot render (Office documents, archives, APKs…) get a detail card with an
 * "Abrir com" action, so the user is never blocked.
 */
class ViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityViewerBinding
    private var paths: List<String> = emptyList()
    private var index = 0
    private var generation = 0
    private var mediaPlayer: MediaPlayer? = null
    private var audioPrepared = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var progressRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val queue = ViewerQueue.paths()
        if (queue.isNotEmpty()) {
            paths = queue
            index = ViewerQueue.startIndex().coerceIn(0, queue.lastIndex)
        } else {
            val single = intent.getStringExtra(EXTRA_PATH)
            if (!single.isNullOrBlank()) {
                paths = listOf(single)
            }
        }
        savedInstanceState?.getInt(STATE_INDEX, 0)?.let { saved ->
            index = saved.coerceIn(0, (paths.size - 1).coerceAtLeast(0))
        }

        binding.btnPrev.setOnClickListener { navigate(-1) }
        binding.btnNext.setOnClickListener { navigate(1) }
        binding.btnShare.setOnClickListener { shareCurrent() }
        binding.btnOpen.setOnClickListener { openExternally() }
        binding.fallbackOpen.setOnClickListener { openExternally() }
        binding.audioPlay.setOnClickListener { toggleAudio() }
        binding.audioSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    mediaPlayer?.let { player ->
                        if (audioPrepared) {
                            runCatching { player.seekTo(progress) }
                            binding.audioCurrent.text = formatDuration(progress.toLong())
                        }
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        showCurrent()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_INDEX, index)
    }

    override fun onPause() {
        super.onPause()
        if (binding.videoView.isPlaying) binding.videoView.pause()
        mediaPlayer?.let { player ->
            if (audioPrepared && player.isPlaying) {
                runCatching { player.pause() }
                binding.audioPlay.text = "Reproduzir"
                binding.audioPlay.setIconResource(android.R.drawable.ic_media_play)
            }
        }
        stopProgressUpdates()
    }

    override fun onDestroy() {
        releasePlayers()
        binding.imageView.setImageDrawable(null)
        binding.scrollContent.removeAllViews()
        super.onDestroy()
    }

    private fun showCurrent() {
        if (paths.isEmpty()) {
            finish()
            return
        }
        index = index.coerceIn(0, paths.lastIndex)
        val currentGeneration = ++generation
        releasePlayers()
        hideAllContent()

        val file = File(paths[index])
        binding.toolbar.title = file.name
        binding.toolbar.subtitle = subtitleFor(file)
        updateNavigationButtons()

        if (!file.exists() || !file.isFile) {
            showFallback(
                file,
                R.drawable.ic_file,
                "Arquivo indisponível",
                "O arquivo não existe mais ou não pode ser acessado."
            )
            return
        }

        when (FileTypes.categoryOf(file.name)) {
            FileCategory.IMAGES -> showImage(file, currentGeneration)
            FileCategory.VIDEOS -> showVideo(file)
            FileCategory.AUDIO -> showAudio(file)
            FileCategory.DOCUMENTS -> when {
                FileTypes.isPdf(file.name) -> renderPdf(file, currentGeneration)
                FileTypes.isTextDocument(file.name) -> showText(file, currentGeneration)
                else -> showFallback(
                    file,
                    R.drawable.ic_document,
                    "Documento sem visualização interna",
                    "Este formato precisa de um aplicativo externo. Toque em “Abrir com”."
                )
            }
            FileCategory.OTHER -> showFallback(
                file,
                UiIcons.forFile(FileCategory.OTHER, file.name),
                "Sem visualização interna",
                "Este tipo de arquivo precisa de um aplicativo externo. Toque em “Abrir com”."
            )
        }
    }

    private fun subtitleFor(file: File): String {
        val parts = ArrayList<String>(4)
        FileTypes.originOf(file.absolutePath)?.let { parts.add(it) }
        if (file.exists()) {
            parts.add(FileTypes.formatSize(file.length()))
            parts.add(FileTypes.formatDate(file.lastModified()))
        }
        return parts.joinToString(" • ")
    }

    private fun showImage(file: File, currentGeneration: Int) {
        binding.imageView.visibility = View.VISIBLE
        binding.imageView.setImageDrawable(null)
        binding.content.setBackgroundColor(Color.BLACK)
        showLoading("Abrindo imagem…")
        val metrics = resources.displayMetrics
        val target = (maxOf(metrics.widthPixels, metrics.heightPixels) * 2)
            .coerceIn(900, 3200)
        ThumbnailLoader.load(file.absolutePath, target) { bitmap ->
            if (currentGeneration != generation || paths.getOrNull(index) != file.absolutePath) {
                return@load
            }
            hideLoading()
            if (bitmap == null) {
                binding.imageView.visibility = View.GONE
                showFallback(
                    file,
                    R.drawable.ic_image,
                    "Imagem não pôde ser aberta",
                    "O formato pode não ser compatível. Use “Abrir com”."
                )
            } else {
                binding.imageView.setImageBitmap(bitmap)
                binding.imageView.resetZoom()
            }
        }
    }

    private fun showVideo(file: File) {
        binding.videoView.visibility = View.VISIBLE
        binding.content.setBackgroundColor(Color.BLACK)
        showLoading("Preparando vídeo…")
        try {
            val controller = MediaController(this)
            controller.setAnchorView(binding.videoView)
            binding.videoView.setMediaController(controller)
            binding.videoView.setVideoPath(file.absolutePath)
            binding.videoView.setOnPreparedListener { player ->
                hideLoading()
                player.isLooping = false
                binding.videoView.start()
            }
            binding.videoView.setOnErrorListener { _, _, _ ->
                hideLoading()
                binding.videoView.visibility = View.GONE
                showFallback(
                    file,
                    R.drawable.ic_video,
                    "Vídeo não pôde ser reproduzido",
                    "O formato pode não ser compatível com o player do aparelho. Use “Abrir com”."
                )
                true
            }
        } catch (_: Throwable) {
            hideLoading()
            binding.videoView.visibility = View.GONE
            showFallback(
                file,
                R.drawable.ic_video,
                "Vídeo não pôde ser reproduzido",
                "Não foi possível abrir este vídeo. Use “Abrir com”."
            )
        }
    }

    private fun showAudio(file: File) {
        binding.audioPanel.visibility = View.VISIBLE
        binding.content.setBackgroundColor(ContextCompat.getColor(this, R.color.ink))
        binding.audioTitle.text = file.name
        binding.audioCurrent.text = "00:00"
        binding.audioTotal.text = "00:00"
        binding.audioSeek.progress = 0
        binding.audioSeek.max = 0
        binding.audioPlay.text = "Carregando…"
        binding.audioPlay.setIconResource(android.R.drawable.ic_media_play)
        binding.audioPlay.isEnabled = false
        showLoading("Preparando áudio…")

        try {
            val player = MediaPlayer()
            mediaPlayer = player
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            player.setDataSource(file.absolutePath)
            player.setOnPreparedListener {
                audioPrepared = true
                hideLoading()
                binding.audioPlay.isEnabled = true
                binding.audioSeek.max = player.duration.coerceAtLeast(0)
                binding.audioTotal.text = formatDuration(player.duration.toLong())
                it.start()
                binding.audioPlay.text = "Pausar"
                binding.audioPlay.setIconResource(android.R.drawable.ic_media_pause)
                startProgressUpdates()
            }
            player.setOnCompletionListener {
                binding.audioPlay.text = "Reproduzir"
                binding.audioPlay.setIconResource(android.R.drawable.ic_media_play)
                binding.audioSeek.progress = 0
                binding.audioCurrent.text = "00:00"
            }
            player.setOnErrorListener { _, _, _ ->
                hideLoading()
                releasePlayers()
                showFallback(
                    file,
                    R.drawable.ic_audio,
                    "Áudio não pôde ser reproduzido",
                    "O formato pode não ser compatível. Use “Abrir com”."
                )
                true
            }
            player.prepareAsync()
        } catch (_: Throwable) {
            hideLoading()
            showFallback(
                file,
                R.drawable.ic_audio,
                "Áudio não pôde ser reproduzido",
                "Não foi possível abrir este áudio. Use “Abrir com”."
            )
        }
    }

    private fun toggleAudio() {
        val player = mediaPlayer ?: return
        if (!audioPrepared) return
        if (player.isPlaying) {
            player.pause()
            binding.audioPlay.text = "Reproduzir"
            binding.audioPlay.setIconResource(android.R.drawable.ic_media_play)
        } else {
            player.start()
            binding.audioPlay.text = "Pausar"
            binding.audioPlay.setIconResource(android.R.drawable.ic_media_pause)
            startProgressUpdates()
        }
    }

    private fun startProgressUpdates() {
        stopProgressUpdates()
        val runnable = object : Runnable {
            override fun run() {
                val player = mediaPlayer ?: return
                if (!audioPrepared) return
                runCatching {
                    val position = player.currentPosition
                    binding.audioSeek.progress = position
                    binding.audioCurrent.text = formatDuration(position.toLong())
                }
                mainHandler.postDelayed(this, 300L)
            }
        }
        progressRunnable = runnable
        mainHandler.post(runnable)
    }

    private fun stopProgressUpdates() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        progressRunnable = null
    }

    private fun renderPdf(file: File, currentGeneration: Int) {
        binding.scrollView.visibility = View.VISIBLE
        binding.scrollView.setBackgroundColor(ContextCompat.getColor(this, R.color.cream))
        binding.scrollContent.removeAllViews()
        showLoading("Abrindo PDF…")

        Thread {
            var descriptor: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            try {
                descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(descriptor)
                val total = renderer.pageCount
                val maxPages = minOf(total, MAX_PDF_PAGES)
                val width = resources.displayMetrics.widthPixels.coerceIn(480, 1000)
                for (pageIndex in 0 until maxPages) {
                    if (currentGeneration != generation) break
                    val page = renderer.openPage(pageIndex)
                    try {
                        val scale = if (page.width > 0) width.toFloat() / page.width else 1f
                        val height = (page.height * scale).toInt().coerceAtLeast(1)
                        // PdfRenderer requires an ARGB_8888 destination bitmap.
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        val matrix = Matrix().apply { setScale(scale, scale) }
                        page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val label = pageIndex + 1
                        runOnUiThread {
                            if (currentGeneration == generation) {
                                addPdfPage(bitmap, label)
                            } else {
                                bitmap.recycle()
                            }
                        }
                    } finally {
                        page.close()
                    }
                }
                runOnUiThread {
                    if (currentGeneration != generation) return@runOnUiThread
                    hideLoading()
                    if (total > maxPages) addPdfNote(
                        "Mostrando as primeiras $maxPages páginas de $total."
                    )
                }
            } catch (error: Throwable) {
                Log.e(TAG, "Falha ao renderizar PDF ${file.absolutePath}", error)
                runOnUiThread {
                    if (currentGeneration != generation) return@runOnUiThread
                    hideLoading()
                    binding.scrollView.visibility = View.GONE
                    showFallback(
                        file,
                        R.drawable.ic_document,
                        "PDF não pôde ser aberto",
                        "Não foi possível renderizar este PDF. Use “Abrir com”."
                    )
                }
            } finally {
                runCatching { renderer?.close() }
                runCatching { descriptor?.close() }
            }
        }.start()
    }

    private fun addPdfPage(bitmap: Bitmap, pageNumber: Int) {
        binding.loadingPanel.visibility = View.GONE
        val image = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(bitmap)
            contentDescription = "Página $pageNumber"
        }
        binding.scrollContent.addView(image)
    }

    private fun addPdfNote(text: String) {
        val note = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            this.text = text
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@ViewerActivity, R.color.ink_soft))
            setPadding(14, 12, 14, 22)
        }
        binding.scrollContent.addView(note)
    }

    private fun showText(file: File, currentGeneration: Int) {
        binding.scrollView.visibility = View.VISIBLE
        binding.scrollView.setBackgroundColor(ContextCompat.getColor(this, R.color.paper))
        binding.scrollContent.removeAllViews()
        showLoading("Lendo arquivo…")
        Thread {
            val result = runCatching { readLimitedText(file) }
            runOnUiThread {
                if (currentGeneration != generation) return@runOnUiThread
                hideLoading()
                result.onSuccess { (text, truncated) ->
                    val view = TextView(this).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                        this.text = text
                        textSize = 13.5f
                        setTextColor(ContextCompat.getColor(this@ViewerActivity, R.color.ink))
                        setPadding(16, 16, 16, 28)
                        setLineSpacing(4f, 1f)
                        setTextIsSelectable(true)
                    }
                    binding.scrollContent.addView(view)
                    if (truncated) addPdfNote("Arquivo grande: mostrando apenas o início do texto.")
                }.onFailure {
                    binding.scrollView.visibility = View.GONE
                    showFallback(
                        file,
                        R.drawable.ic_document,
                        "Texto não pôde ser lido",
                        "O arquivo pode não estar em UTF-8. Use “Abrir com”."
                    )
                }
            }
        }.start()
    }

    private fun readLimitedText(file: File): Pair<String, Boolean> {
        val limit = MAX_TEXT_BYTES
        val truncated = file.length() > limit
        val bytes = file.inputStream().use { input ->
            val size = minOf(limit.toLong(), file.length()).coerceAtLeast(0L).toInt()
            val buffer = ByteArray(size)
            var total = 0
            while (total < buffer.size) {
                val read = input.read(buffer, total, buffer.size - total)
                if (read <= 0) break
                total += read
            }
            buffer.copyOf(total)
        }
        return String(bytes, Charsets.UTF_8) to truncated
    }

    private fun showFallback(
        file: File,
        iconRes: Int,
        title: String,
        message: String
    ) {
        binding.fallbackPanel.visibility = View.VISIBLE
        binding.content.setBackgroundColor(ContextCompat.getColor(this, R.color.cream))
        binding.fallbackIcon.setImageResource(iconRes)
        binding.fallbackIcon.setColorFilter(ContextCompat.getColor(this, R.color.ink_soft))
        binding.fallbackTitle.text = file.name
        binding.fallbackMessage.text = buildString {
            append(title).append("\n\n")
            append(message)
            if (file.exists()) {
                append("\n\n").append(FileTypes.formatSize(file.length()))
                append(" • ").append(FileTypes.mimeOf(file.name))
            }
        }
    }

    private fun navigate(delta: Int) {
        val next = index + delta
        if (next !in paths.indices) return
        index = next
        binding.scrollView.scrollTo(0, 0)
        binding.scrollContent.removeAllViews()
        showCurrent()
    }

    private fun updateNavigationButtons() {
        binding.btnPrev.isEnabled = index > 0
        binding.btnNext.isEnabled = index < paths.lastIndex
        binding.btnPrev.alpha = if (index > 0) 1f else 0.35f
        binding.btnNext.alpha = if (index < paths.lastIndex) 1f else 0.35f
    }

    private fun openExternally() {
        val file = File(paths.getOrNull(index) ?: return)
        if (!file.exists()) {
            toast("Arquivo indisponível.")
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, FileTypes.mimeOf(file.name))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri(file.name, uri)
            }
            startActivity(Intent.createChooser(intent, "Abrir com"))
        } catch (_: Throwable) {
            toast("Nenhum aplicativo encontrado para abrir este arquivo.")
        }
    }

    private fun shareCurrent() {
        val file = File(paths.getOrNull(index) ?: return)
        if (!file.exists()) {
            toast("Arquivo indisponível.")
            return
        }
        try {
            val uri: Uri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = FileTypes.mimeOf(file.name)
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(file.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.share_with)))
        } catch (_: Throwable) {
            toast("Nenhum aplicativo disponível para compartilhar.")
        }
    }

    private fun releasePlayers() {
        stopProgressUpdates()
        audioPrepared = false
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        runCatching { binding.videoView.stopPlayback() }
    }

    private fun hideAllContent() {
        binding.imageView.visibility = View.GONE
        binding.videoView.visibility = View.GONE
        binding.scrollView.visibility = View.GONE
        binding.audioPanel.visibility = View.GONE
        binding.fallbackPanel.visibility = View.GONE
        binding.loadingPanel.visibility = View.GONE
    }

    private fun showLoading(message: String) {
        binding.loadingText.text = message
        binding.loadingPanel.visibility = View.VISIBLE
    }

    private fun hideLoading() {
        binding.loadingPanel.visibility = View.GONE
    }

    private fun formatDuration(milliseconds: Long): String {
        val totalSeconds = (milliseconds / 1000L).coerceAtLeast(0L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale("pt", "BR"), "%02d:%02d", minutes, seconds)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "ViewerActivity"
        const val EXTRA_PATH = "viewer_path"
        private const val STATE_INDEX = "viewer_index"
        private const val MAX_PDF_PAGES = 15
        private const val MAX_TEXT_BYTES = 2_000_000
    }
}

/**
 * Small hand-off between the list/gallery and the viewer. Passing tens of thousands of
 * paths through an Intent would exceed the Binder limit, so the activity reads the
 * in-process queue instead.
 */
object ViewerQueue {
    private var queue: List<String> = emptyList()
    private var start: Int = 0

    fun set(paths: List<String>, startIndex: Int) {
        queue = paths.toList()
        start = startIndex.coerceIn(0, (paths.size - 1).coerceAtLeast(0))
    }

    fun paths(): List<String> = queue

    fun startIndex(): Int = start
}
