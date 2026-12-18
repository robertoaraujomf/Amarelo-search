package com.amarelo.search

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.MediaScannerConnection
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.button.MaterialButton
import com.amarelo.search.databinding.ActivityMainBinding
import com.amarelo.search.databinding.DialogDefaultManagerBinding
import com.amarelo.search.databinding.DialogInputBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: VirtualStore
    private lateinit var repo: FileRepository
    private lateinit var adapter: FileListAdapter
    private lateinit var galleryAdapter: GalleryAdapter
    private lateinit var prefs: android.content.SharedPreferences

    private var optimize = false
    private var galleryMode = false
    private var galleryFilter: FileCategory? = null
    private var galleryOriginFilter: String? = null
    private var currentRealDir: File? = null
    private var currentVirtualPath = ""
    private var index: FileIndex? = null
    private var virtualTree: VirtualTree? = null
    private var storageRoots: List<StorageRoot> = emptyList()

    private var baseItems: List<UiItem> = emptyList()
    private var currentItems: List<UiItem> = emptyList()
    private var searchQuery = ""
    private var suppressSearch = false
    private val searchRunnable = Runnable { applyFilterAndSubmit() }

    private var selectionMode = false
    private val selectedKeys = LinkedHashSet<String>()
    private var actionMode: ActionMode? = null

    private var scanning = false
    private var scanGeneration = 0
    private var afterScan: (() -> Unit)? = null
    private var lastProgressUpdate = 0L

    private var nonPhotoScanning = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private enum class MediaFilter { NONE, NON_PHOTO, STICKERS, GIFS, GIFS_AND_STICKERS }

    private var mediaFilter = MediaFilter.NONE
    private var nonPhotoPaths: Set<String> = emptySet()
    private var nonPhotoPathsIndex: FileIndex? = null
    private var mediaFilterGeneration = 0

    private var permissionGranted = false
    private var defaultManagerPromptShown = false
    private var searchView: SearchView? = null
    private var suppressCheckbox = false
    private var suppressSelectAll = false
    private var galleryVisibleKeys: List<String> = emptyList()
    private var lastGalleryFilterSignature: String? = null
    private lateinit var googlePhotosSync: GooglePhotosSync
    private var syncSnapshot: GooglePhotosSync.Snapshot? = null
    private var awaitingGooglePhotosReturn = false
    private var pendingSyncAfterConnect = false

    private val googleAccountLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val accountName = if (result.resultCode == Activity.RESULT_OK) {
            data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        } else {
            null
        }
        if (accountName.isNullOrBlank()) {
            pendingSyncAfterConnect = false
            refreshSyncSnapshotAsync()
            return@registerForActivityResult
        }
        googlePhotosSync.setConnectedAccount(accountName)
        syncSnapshot = runCatching { googlePhotosSync.buildSnapshot() }.getOrNull()
        if (optimize && galleryMode) applyFilterAndSubmit() else updateSyncUi()
        val shouldSync = pendingSyncAfterConnect
        pendingSyncAfterConnect = false
        if (shouldSync) syncPendingMedia()
    }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        applyPermissionChange()
    }

    private val selectionCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            mode.menuInflater.inflate(R.menu.menu_selection, menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val items = selectedItems()
            val single = items.size == 1
            menu.findItem(R.id.action_rename)?.isVisible = single && items.first().canRename
            menu.findItem(R.id.action_info)?.isVisible = single
            menu.findItem(R.id.action_move)?.isVisible = items.isNotEmpty() && items.all { it.canMove }
            menu.findItem(R.id.action_share)?.isVisible =
                items.any { it.realPath != null && !it.isFolder }
            menu.findItem(R.id.action_delete)?.isVisible = items.isNotEmpty() && items.all { it.canDelete }
            mode.title = getString(R.string.selection_title, items.size)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val items = selectedItems()
            if (items.isEmpty()) {
                finishSelection()
                return true
            }
            return when (item.itemId) {
                R.id.action_rename -> {
                    showRenameDialog(items.first())
                    true
                }
                R.id.action_move -> {
                    moveSelection(items)
                    true
                }
                R.id.action_delete -> {
                    confirmDelete(items)
                    true
                }
                R.id.action_share -> {
                    shareItems(items)
                    true
                }
                R.id.action_info -> {
                    showInfo(items.first())
                    true
                }
                else -> false
            }
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            selectionMode = false
            selectedKeys.clear()
            actionMode = null
            adapter.updateSelection(false, emptySet())
            galleryAdapter.updateSelection(false, emptySet())
            syncSelectAllCheckbox()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        defaultManagerPromptShown =
            savedInstanceState?.getBoolean(STATE_DEFAULT_MANAGER_PROMPTED) ?: false
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        binding.toolbar.setNavigationOnClickListener { goUp() }

        store = VirtualStore(this)
        repo = FileRepository(this)
        googlePhotosSync = GooglePhotosSync(this)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        optimize = prefs.getBoolean(KEY_OPTIMIZE, false)
        galleryMode = prefs.getBoolean(KEY_GALLERY, false) && optimize
        storageRoots = runCatching { repo.storageRoots() }.getOrDefault(emptyList())

        val savedReal = prefs.getString(KEY_LAST_REAL, null)?.let(::File)
        currentRealDir = savedReal?.takeIf { it.exists() && it.isDirectory }
            ?: storageRoots.firstOrNull()?.dir
            ?: Environment.getExternalStorageDirectory()

        setupRecycler()
        setupCheckbox()
        binding.grantButton.setOnClickListener { requestStorageAccess() }
        binding.fab.setOnClickListener { showNewFolderDialog() }
        binding.selectNonPhotos.setOnClickListener { toggleNonPhotoFilter() }
        binding.selectStickers.setOnClickListener { toggleStickerFilter() }
        binding.selectGifs.setOnClickListener { toggleGifFilter() }
        binding.selectGifsStickers.setOnClickListener { toggleGalleryMediaFilter() }
        binding.deleteWebp.setOnClickListener { confirmDeleteWebp() }
        binding.deleteOpus.setOnClickListener { confirmDeleteOpus() }
        binding.syncNow.setOnClickListener { syncPendingMedia() }
        binding.connectGoogle.setOnClickListener {
            pendingSyncAfterConnect = false
            launchGoogleAccountPicker()
        }
        binding.checkSelectAll.setOnCheckedChangeListener { _, checked ->
            if (!suppressSelectAll) setAllVisibleSelection(checked)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    selectionMode -> finishSelection()
                    searchQuery.isNotEmpty() -> clearSearch()
                    galleryMode -> setGalleryMode(false)
                    canGoUp() -> goUp()
                    else -> finish()
                }
            }
        })

        permissionGranted = hasAllFilesAccess()
        render()
    }

    override fun onResume() {
        super.onResume()
        val granted = hasAllFilesAccess()
        if (granted != permissionGranted) {
            permissionGranted = granted
            if (granted) {
                storageRoots = runCatching { repo.storageRoots() }.getOrDefault(emptyList())
                if (currentRealDir == null || currentRealDir?.exists() != true) {
                    currentRealDir = storageRoots.firstOrNull()?.dir
                        ?: Environment.getExternalStorageDirectory()
                }
                index = null
                render()
            } else {
                render()
            }
        }
        if (awaitingGooglePhotosReturn) {
            awaitingGooglePhotosReturn = false
            refreshSyncSnapshotAsync()
        }
        binding.root.post { maybeAskDefaultFileManager() }
    }

    override fun onPause() {
        super.onPause()
        currentRealDir?.let { prefs.edit().putString(KEY_LAST_REAL, it.absolutePath).apply() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_DEFAULT_MANAGER_PROMPTED, defaultManagerPromptShown)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        val searchItem = menu.findItem(R.id.action_search)
        searchView = searchItem?.actionView as? SearchView
        searchView?.queryHint = "Buscar nesta pasta"
        searchView?.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                if (!suppressSearch) {
                    searchQuery = query.orEmpty()
                    mainHandler.removeCallbacks(searchRunnable)
                    applyFilterAndSubmit()
                }
                return true
            }

            override fun onQueryTextChange(query: String?): Boolean {
                if (suppressSearch) return true
                if (selectionMode) finishSelection()
                searchQuery = query.orEmpty()
                // In gallery mode every keystroke rebuilds the unified list. Debounce so a
                // fast typist triggers one build instead of one per character.
                mainHandler.removeCallbacks(searchRunnable)
                mainHandler.postDelayed(searchRunnable, 180L)
                return true
            }
        })
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_refresh -> {
                refreshAll()
                true
            }
            R.id.action_about -> {
                showAbout()
                true
            }
            R.id.action_storages -> {
                showStoragePicker()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun setupRecycler() {
        val onClick: (UiItem) -> Unit = { item ->
            if (selectionMode) toggleSelection(item) else openItem(item)
        }
        val onLongClick: (UiItem) -> Unit = { item ->
            if (selectionMode) toggleSelection(item) else startSelection(item)
        }
        adapter = FileListAdapter(onClick, onLongClick)
        galleryAdapter = GalleryAdapter(
            onClick,
            onLongClick,
            onToggleDay = { header, checked -> setDaySelection(header, checked) }
        )
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter
    }

    private fun setupCheckbox() {
        suppressCheckbox = true
        binding.checkOptimize.isChecked = optimize
        binding.checkGallery.isChecked = galleryMode
        suppressCheckbox = false

        binding.checkOptimize.setOnCheckedChangeListener { _, checked ->
            if (suppressCheckbox || checked == optimize) return@setOnCheckedChangeListener
            optimize = checked
            prefs.edit().putBoolean(KEY_OPTIMIZE, optimize).apply()
            if (!optimize) {
                galleryMode = false
                galleryFilter = null
                binding.galleryTypeGroup.check(R.id.chipAll)
                resetOriginFilter()
                prefs.edit().putBoolean(KEY_GALLERY, false).apply()
                suppressCheckbox = true
                binding.checkGallery.isChecked = false
                suppressCheckbox = false
            }
            finishSelection()
            clearSearchState()
            resetMediaFilter()
            currentVirtualPath = ""
            virtualTree = null
            if (optimize) {
                if (index == null) ensureIndex(force = false) { render() } else render()
            } else {
                if (currentRealDir == null) {
                    currentRealDir = storageRoots.firstOrNull()?.dir
                        ?: Environment.getExternalStorageDirectory()
                }
                render()
            }
        }

        binding.checkGallery.setOnCheckedChangeListener { _, checked ->
            if (suppressCheckbox || checked == galleryMode) return@setOnCheckedChangeListener
            galleryMode = checked
            if (checked && !optimize) {
                optimize = true
                prefs.edit().putBoolean(KEY_OPTIMIZE, true).apply()
                suppressCheckbox = true
                binding.checkOptimize.isChecked = true
                suppressCheckbox = false
                virtualTree = null
            }
            prefs.edit().putBoolean(KEY_GALLERY, galleryMode).apply()
            finishSelection()
            clearSearchState()
            resetMediaFilter()
            if (galleryMode && index == null) {
                ensureIndex(force = false) { render() }
            } else {
                render()
            }
        }

        setupGalleryFilters()
    }

    private fun setupGalleryFilters() {
        binding.galleryTypeGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            galleryFilter = when (checkedIds.firstOrNull()) {
                R.id.chipImages -> FileCategory.IMAGES
                R.id.chipVideos -> FileCategory.VIDEOS
                else -> null
            }
            if (galleryMode) {
                if (selectionMode) finishSelection()
                applyFilterAndSubmit()
            }
        }
        binding.originFilter.setOnClickListener { showOriginFilterDialog() }
    }

    private fun showOriginFilterDialog() {
        val activeIndex = index ?: return
        val origins = Gallery.origins(activeIndex.files)
        val labels = ArrayList<String>(origins.size + 1)
        labels.add("Todas as origens")
        labels.addAll(origins)
        val checked = galleryOriginFilter?.let { origins.indexOf(it) + 1 } ?: 0
        MaterialAlertDialogBuilder(this)
            .setTitle("Filtrar por origem")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                galleryOriginFilter = if (which == 0) null else origins[which - 1]
                updateOriginFilterLabel()
                dialog.dismiss()
                if (selectionMode) finishSelection()
                if (galleryMode) applyFilterAndSubmit()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updateOriginFilterLabel() {
        binding.originFilter.text = galleryOriginFilter
            ?.let { "Origem: $it" }
            ?: "Origem: todas"
    }

    private fun resetOriginFilter() {
        galleryOriginFilter = null
        updateOriginFilterLabel()
    }

    private fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val packageUri = Uri.parse("package:$packageName")
            val appIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri)
            try {
                startActivity(appIntent)
            } catch (_: Throwable) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (_: Throwable) {
                    toast("Abra as configurações do Android e permita o acesso a todos os arquivos.")
                }
            }
        } else {
            storagePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    private fun applyPermissionChange() {
        permissionGranted = hasAllFilesAccess()
        if (permissionGranted) {
            storageRoots = runCatching { repo.storageRoots() }.getOrDefault(emptyList())
            index = null
        }
        render()
    }

    private fun render() {
        permissionGranted = hasAllFilesAccess()
        if (!permissionGranted) {
            renderNoPermission()
            return
        }

        binding.permissionCard.isVisible = false
        binding.footer.isVisible = true

        if (optimize) {
            val activeIndex = index
            if (activeIndex == null) {
                baseItems = emptyList()
                currentItems = emptyList()
                adapter.submitList(emptyList())
                galleryAdapter.submitList(emptyList())
                binding.recycler.isVisible = false
                binding.emptyView.isVisible = false
                binding.fab.isVisible = false
                binding.imageTools.isVisible = false
                binding.galleryFilters.isVisible = false
                binding.originFilter.isVisible = false
                binding.checkSelectAll.isVisible = false
                binding.gallerySyncBar.isVisible = false
                binding.footer.text = ""
                setBreadcrumb(listOf(Crumb("Árvore otimizada", null)))
                binding.toolbar.navigationIcon = null
                if (!scanning) ensureIndex(force = false) { render() }
                return
            }

            val tree = VirtualTree.build(activeIndex, store)
            virtualTree = tree

            if (galleryMode) {
                binding.galleryFilters.isVisible = true
                binding.originFilter.isVisible = true
                binding.imageTools.isVisible = true
                binding.checkSelectAll.isVisible = true
                binding.gallerySyncBar.isVisible = true
                updateImageTools()
                binding.fab.isVisible = false
                binding.recycler.isVisible = true
                showGalleryAdapter()
                updateBreadcrumbGallery()
                applyFilterAndSubmit()
                updateNavigationIcon(true)
                return
            }

            binding.galleryFilters.isVisible = false
            binding.originFilter.isVisible = false
            binding.checkSelectAll.isVisible = false
            binding.gallerySyncBar.isVisible = false
            var path = currentVirtualPath
            if (path.isNotEmpty() && tree.folder(path) == null) {
                path = tree.nearestExistingParent(path)
                currentVirtualPath = path
            }
            baseItems = tree.itemsAt(path)
            binding.recycler.isVisible = true
            showListAdapter()
            applyFilterAndSubmit()
            updateBreadcrumbVirtual(path)

            val folderCount = baseItems.count { it.isFolder }
            val fileCount = baseItems.count { !it.isFolder }
            val directSize = tree.directFiles(path).sumOf { it.size }
            binding.footer.text = buildString {
                append(folderCount).append(' ')
                append(FileTypes.plural(folderCount, "pasta", "pastas"))
                append(" • ").append(fileCount).append(' ')
                append(FileTypes.plural(fileCount, "arquivo", "arquivos"))
                append(" • ").append(FileTypes.formatSize(directSize))
                append("   •   Árvore otimizada sem cópias")
                if (activeIndex.truncated) append(" • índice limitado")
            }
            binding.fab.isVisible = path.isNotEmpty() && !tree.isConversationFolder(path)
            binding.fab.text = getString(R.string.new_folder) + " virtual"
            binding.imageTools.isVisible =
                path == FileCategory.IMAGES.folderName || path == FileCategory.VIDEOS.folderName
            updateImageTools()
            updateNavigationIcon(canGoUp())
        } else {
            virtualTree = null
            binding.galleryFilters.isVisible = false
            binding.originFilter.isVisible = false
            binding.checkSelectAll.isVisible = false
            binding.gallerySyncBar.isVisible = false
            var dir = currentRealDir
            val roots = if (index != null) index!!.roots else storageRoots
            if (dir == null || !dir.exists() || !dir.isDirectory) {
                dir = roots.firstOrNull()?.dir ?: Environment.getExternalStorageDirectory()
            }
            currentRealDir = dir
            val children = repo.listRealDirectory(dir)
            baseItems = children.map { toRealItem(it) }
            binding.recycler.isVisible = true
            showListAdapter()
            applyFilterAndSubmit()
            updateBreadcrumbReal(dir)

            val folderCount = baseItems.count { it.isFolder }
            val fileCount = baseItems.size - folderCount
            val totalSize = baseItems.filter { !it.isFolder }.sumOf { it.size }
            binding.footer.text = buildString {
                append(folderCount).append(' ')
                append(FileTypes.plural(folderCount, "pasta", "pastas"))
                append(" • ").append(fileCount).append(' ')
                append(FileTypes.plural(fileCount, "arquivo", "arquivos"))
                append(" • ").append(FileTypes.formatSize(totalSize))
                append("   •   Árvore original")
            }
            binding.fab.isVisible = true
            binding.fab.text = getString(R.string.new_folder)
            binding.imageTools.isVisible = false
            updateNavigationIcon(canGoUp())
        }
    }

    private fun showListAdapter() {
        if (binding.recycler.adapter !== adapter) {
            binding.recycler.adapter = adapter
        }
        val manager = binding.recycler.layoutManager
        if (manager !is LinearLayoutManager) {
            binding.recycler.layoutManager = LinearLayoutManager(this)
        }
        if (binding.recycler.itemAnimator == null) {
            binding.recycler.itemAnimator = DefaultItemAnimator()
        }
        val bottom = dp(96)
        if (binding.recycler.paddingBottom != bottom) {
            binding.recycler.setPadding(
                binding.recycler.paddingLeft,
                binding.recycler.paddingTop,
                binding.recycler.paddingRight,
                bottom
            )
        }
    }

    private fun showGalleryAdapter() {
        val manager = binding.recycler.layoutManager
        if (manager !is MosaicLayoutManager) {
            binding.recycler.layoutManager = MosaicLayoutManager(
                isHeader = { position -> galleryAdapter.isHeaderAt(position) },
                aspectRatio = { position -> galleryAdapter.aspectRatioAt(position) }
            )
        }
        if (binding.recycler.adapter !== galleryAdapter) {
            binding.recycler.adapter = galleryAdapter
        }
        // Selection updates use payloads; disabling item animations keeps every card
        // exactly in place instead of cross-fading or shifting while it is checked.
        if (binding.recycler.itemAnimator != null) {
            binding.recycler.itemAnimator = null
        }
        val bottom = dp(12)
        if (binding.recycler.paddingBottom != bottom) {
            binding.recycler.setPadding(
                binding.recycler.paddingLeft,
                binding.recycler.paddingTop,
                binding.recycler.paddingRight,
                bottom
            )
        }
    }

    private fun renderNoPermission() {
        binding.permissionCard.isVisible = true
        binding.recycler.isVisible = false
        binding.emptyView.isVisible = false
        binding.fab.isVisible = false
        binding.imageTools.isVisible = false
        binding.galleryFilters.isVisible = false
        binding.originFilter.isVisible = false
        binding.checkSelectAll.isVisible = false
        binding.gallerySyncBar.isVisible = false
        binding.footer.isVisible = false
        binding.progressOverlay.isVisible = false
        binding.breadcrumb.removeAllViews()
        binding.toolbar.navigationIcon = null
        adapter.submitList(emptyList())
        galleryAdapter.submitList(emptyList())
        baseItems = emptyList()
        currentItems = emptyList()
    }

    private fun toRealItem(file: File): UiItem {
        val isDir = file.isDirectory
        val category = if (isDir) null else FileTypes.categoryOf(file.name)
        return UiItem(
            key = if (isDir) "D:${file.absolutePath}" else "F:${file.absolutePath}",
            kind = if (isDir) ItemKind.REAL_FOLDER else ItemKind.REAL_FILE,
            name = file.name.ifBlank { file.absolutePath },
            subtitle = if (isDir) {
                "Pasta"
            } else {
                "${FileTypes.formatSize(file.length())} • ${FileTypes.formatDate(file.lastModified())}"
            },
            category = category,
            realPath = file.absolutePath,
            size = if (isDir) 0L else file.length(),
            lastModified = file.lastModified(),
            iconRes = if (isDir) R.drawable.ic_folder else UiIcons.forFile(category ?: FileCategory.OTHER, file.name)
        )
    }

    private fun applyFilterAndSubmit() {
        if (optimize && galleryMode) {
            submitGallery()
            return
        }
        val query = searchQuery.trim().lowercase(Locale.getDefault())
        var filtered = if (query.isEmpty()) {
            baseItems
        } else {
            baseItems.filter { item ->
                item.name.lowercase(Locale.getDefault()).contains(query) ||
                    item.subtitle.lowercase(Locale.getDefault()).contains(query)
            }
        }
        filtered = applyMediaFilter(filtered)
        currentItems = filtered
        adapter.submitList(filtered)
        adapter.updateSelection(selectionMode, selectedKeys)
        galleryAdapter.updateSelection(selectionMode, selectedKeys)
        val empty = filtered.isEmpty() && !scanning
        binding.emptyView.isVisible = empty
        binding.recycler.isVisible = !empty && permissionGranted
        if (empty) {
            if (query.isNotEmpty() || mediaFilter != MediaFilter.NONE) {
                binding.emptyTitle.setText(R.string.no_results)
                binding.emptyHint.text = "Nenhum arquivo corresponde ao filtro."
            } else {
                binding.emptyTitle.setText(R.string.empty_title)
                binding.emptyHint.text = if (optimize) {
                    "Crie uma pasta virtual ou mova arquivos para cá."
                } else {
                    getString(R.string.empty_hint)
                }
            }
        }
        actionMode?.title = getString(R.string.selection_title, selectedKeys.size)
    }

    /**
     * Flattens every user file into one chronological grid. This is the core of the
     * gallery: the user finds received pictures or PDFs without walking through
     * Armazenamento interno › Android › media › com.whatsapp › WhatsApp › Media.
     */
    private fun submitGallery() {
        val activeIndex = index ?: return
        val rows = Gallery.build(
            activeIndex.files,
            searchQuery,
            galleryFilter,
            galleryOriginFilter,
            mediaFilter == MediaFilter.GIFS_AND_STICKERS
        )
        val items = rows.filterIsInstance<GalleryRow.Entry>().map { it.item }
        baseItems = items
        currentItems = items
        galleryVisibleKeys = items.map { it.key }
        val signature = "$searchQuery|${galleryFilter?.name.orEmpty()}|" +
            "${galleryOriginFilter.orEmpty()}|${mediaFilter.name}"
        val resetScroll = lastGalleryFilterSignature != signature
        lastGalleryFilterSignature = signature
        galleryAdapter.updateSyncSnapshot(syncSnapshot)
        galleryAdapter.submitList(rows)
        galleryAdapter.updateSelection(selectionMode, selectedKeys)
        if (resetScroll) binding.recycler.scrollToPosition(0)
        syncSelectAllCheckbox()
        updateSyncUi()

        val empty = items.isEmpty() && !scanning
        binding.emptyView.isVisible = empty
        binding.recycler.isVisible = !empty && permissionGranted
        if (empty) {
            val filtered = searchQuery.isNotBlank() ||
                galleryFilter != null ||
                galleryOriginFilter != null ||
                mediaFilter != MediaFilter.NONE
            if (filtered) {
                binding.emptyTitle.setText(R.string.no_results)
                binding.emptyHint.text = "Nenhuma mídia corresponde ao filtro."
            } else {
                binding.emptyTitle.setText(R.string.empty_title)
                binding.emptyHint.text =
                    "Nenhuma foto, vídeo, GIF ou figurinha foi encontrado para exibir na galeria."
            }
        }

        val totalSize = items.sumOf { it.size }
        val origins = items
            .mapNotNull { FileTypes.originOf(it.realPath.orEmpty()) }
            .distinct()
            .size
        binding.footer.text = buildString {
            append(items.size).append(' ')
            append(FileTypes.plural(items.size, "mídia", "mídias"))
            append(" • ").append(FileTypes.formatSize(totalSize))
            if (origins > 0) {
                append(" • ").append(origins).append(' ')
                append(FileTypes.plural(origins, "origem", "origens"))
            }
            val filterName = galleryFilter?.folderName
            if (filterName != null) append(" • ").append(filterName)
            galleryOriginFilter?.let { append(" • ").append(it) }
            when (mediaFilter) {
                MediaFilter.GIFS_AND_STICKERS -> append(" • Gifs e figurinhas")
                MediaFilter.GIFS -> append(" • Gifs")
                MediaFilter.STICKERS -> append(" • Figurinhas")
                MediaFilter.NON_PHOTO -> append(" • Imagens que não são fotos")
                MediaFilter.NONE -> Unit
            }
            append("   •   Galeria unificada por data e origem")
        }
        actionMode?.title = getString(R.string.selection_title, selectedKeys.size)
    }

    private fun updateNavigationIcon(canGoUp: Boolean) {
        binding.toolbar.navigationIcon = if (canGoUp) {
            ContextCompat.getDrawable(this, R.drawable.ic_back)
        } else {
            null
        }
    }

    private data class Crumb(val label: String, val action: (() -> Unit)?)

    private fun setBreadcrumb(crumbs: List<Crumb>) {
        binding.breadcrumb.removeAllViews()
        crumbs.forEachIndexed { position, crumb ->
            if (position > 0) {
                val separator = TextView(this).apply {
                    text = "›"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink_faint))
                    setPadding(dp(3), 0, dp(3), 0)
                }
                binding.breadcrumb.addView(separator)
            }
            val label = TextView(this).apply {
                text = crumb.label
                textSize = 12.5f
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (crumb.action == null) R.color.ink else R.color.ink_soft
                    )
                )
                typeface = if (crumb.action == null) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setPadding(dp(3), dp(4), dp(3), dp(4))
                if (crumb.action != null) {
                    isClickable = true
                    setOnClickListener { crumb.action.invoke() }
                }
            }
            binding.breadcrumb.addView(label)
        }
        binding.breadcrumbScroll.post { binding.breadcrumbScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun updateBreadcrumbVirtual(path: String) {
        val crumbs = ArrayList<Crumb>()
        if (path.isEmpty()) {
            crumbs.add(Crumb("Árvore otimizada", null))
        } else {
            crumbs.add(Crumb("Árvore otimizada") { navigateVirtual("") })
            var accumulated = ""
            path.split('/').filter { it.isNotBlank() }.forEach { part ->
                accumulated = if (accumulated.isEmpty()) part else "$accumulated/$part"
                val target = accumulated
                crumbs.add(
                    if (target == path) Crumb(part, null)
                    else Crumb(part) { navigateVirtual(target) }
                )
            }
        }
        setBreadcrumb(crumbs)
    }

    private fun updateBreadcrumbGallery() {
        setBreadcrumb(
            listOf(
                Crumb("Árvore otimizada") { setGalleryMode(false) },
                Crumb("Galeria", null)
            )
        )
    }

    private fun updateBreadcrumbReal(dir: File) {
        val crumbs = ArrayList<Crumb>()
        val root = findRootFor(dir)
        if (root == null) {
            crumbs.add(Crumb(dir.name.ifBlank { dir.absolutePath }, null))
        } else {
            val rootIsCurrent = dir.absolutePath == root.dir.absolutePath
            crumbs.add(
                Crumb(
                    root.label,
                    if (rootIsCurrent) null else ({ navigateReal(root.dir) })
                )
            )
            val relative = dir.absolutePath.removePrefix(root.dir.absolutePath).trimStart('/')
            var accumulated = root.dir.absolutePath
            relative.split('/').filter { it.isNotBlank() }.forEach { part ->
                accumulated = "$accumulated/$part"
                val target = File(accumulated)
                crumbs.add(
                    if (target.absolutePath == dir.absolutePath) Crumb(part, null)
                    else Crumb(part) { navigateReal(target) }
                )
            }
        }
        setBreadcrumb(crumbs)
    }

    private fun findRootFor(dir: File): StorageRoot? {
        val roots = if (index != null) index!!.roots else storageRoots
        return roots
            .filter {
                dir.absolutePath == it.dir.absolutePath ||
                    dir.absolutePath.startsWith(it.dir.absolutePath.trimEnd('/') + "/")
            }
            .maxByOrNull { it.dir.absolutePath.length }
    }

    private fun canGoUp(): Boolean {
        if (!permissionGranted) return false
        if (galleryMode) return true
        if (optimize) return currentVirtualPath.isNotEmpty()
        val dir = currentRealDir ?: return false
        val root = findRootFor(dir) ?: return dir.parentFile != null
        return dir.absolutePath != root.dir.absolutePath
    }

    private fun goUp() {
        if (!permissionGranted) return
        if (galleryMode) {
            setGalleryMode(false)
            return
        }
        if (optimize) {
            if (currentVirtualPath.isNotEmpty()) {
                navigateVirtual(currentVirtualPath.substringBeforeLast('/', ""))
            }
        } else {
            val dir = currentRealDir ?: return
            val root = findRootFor(dir)
            if (root != null && dir.absolutePath == root.dir.absolutePath) return
            dir.parentFile?.let { navigateReal(it) }
        }
    }

    private fun setGalleryMode(enabled: Boolean) {
        if (galleryMode == enabled) return
        galleryMode = enabled
        if (!enabled) resetOriginFilter()
        prefs.edit().putBoolean(KEY_GALLERY, enabled).apply()
        suppressCheckbox = true
        binding.checkGallery.isChecked = enabled
        suppressCheckbox = false
        finishSelection()
        clearSearchState()
        resetMediaFilter()
        if (enabled && index == null) {
            ensureIndex(force = false) { render() }
        } else {
            render()
        }
    }

    private fun navigateVirtual(path: String) {
        finishSelection()
        clearSearchState()
        resetMediaFilter()
        galleryMode = false
        resetOriginFilter()
        suppressCheckbox = true
        binding.checkGallery.isChecked = false
        suppressCheckbox = false
        prefs.edit().putBoolean(KEY_GALLERY, false).apply()
        currentVirtualPath = path
        render()
    }

    private fun navigateReal(dir: File) {
        finishSelection()
        clearSearchState()
        resetMediaFilter()
        currentRealDir = dir
        prefs.edit().putString(KEY_LAST_REAL, dir.absolutePath).apply()
        render()
    }

    private fun openItem(item: UiItem) {
        when (item.kind) {
            ItemKind.REAL_FOLDER -> item.realPath?.let { navigateReal(File(it)) }
            ItemKind.VIRTUAL_FOLDER -> item.virtualPath?.let { navigateVirtual(it) }
            ItemKind.REAL_FILE, ItemKind.VIRTUAL_FILE -> openFile(item)
        }
    }

    /**
     * Opens the internal viewer with every file currently displayed, so the user can
     * swipe/advance through a sequence of received photos or PDFs without leaving it.
     */
    private fun openFile(item: UiItem) {
        val path = item.realPath ?: return
        val file = File(path)
        if (!file.exists() || !file.isFile) {
            toast("Arquivo indisponível.")
            return
        }
        val queue = currentItems
            .filter { !it.isFolder && it.realPath != null }
            .map { it.realPath!! }
            .ifEmpty { listOf(path) }
        val start = queue.indexOf(path).coerceAtLeast(0)
        ViewerQueue.set(queue, start)
        startActivity(
            Intent(this, ViewerActivity::class.java)
                .putExtra(ViewerActivity.EXTRA_PATH, path)
        )
    }

    /**
     * Shares one or several selected files at once through Android's share sheet.
     * This is what allows sending 3 photos to WhatsApp or 5 PDFs to e-mail in a single
     * action, instead of repeating the share flow file by file.
     */
    private fun shareItems(items: List<UiItem>) {
        val files = items
            .filter { !it.isFolder }
            .mapNotNull { it.realPath?.let(::File) }
            .filter { it.exists() && it.isFile }
            .distinctBy { it.absolutePath }
        if (files.isEmpty()) {
            toast("Nenhum arquivo disponível para compartilhar.")
            return
        }
        val uris = ArrayList<Uri>(files.size)
        val mimeTypes = HashSet<String>()
        var clipData: ClipData? = null
        files.forEach { file ->
            try {
                val uri = FileProvider.getUriForFile(
                    this,
                    "$packageName.fileprovider",
                    file
                )
                uris.add(uri)
                mimeTypes.add(FileTypes.mimeOf(file.name))
                val currentClip = clipData
                if (currentClip == null) {
                    clipData = ClipData.newRawUri(file.name, uri)
                } else {
                    currentClip.addItem(ClipData.Item(uri))
                }
            } catch (_: Throwable) {
                // Skip files that cannot be exposed through the provider.
            }
        }
        if (uris.isEmpty()) {
            toast("Não foi possível preparar os arquivos para compartilhar.")
            return
        }
        val mime = when {
            mimeTypes.size == 1 -> mimeTypes.first()
            mimeTypes.all { it.startsWith("image/") } -> "image/*"
            mimeTypes.all { it.startsWith("video/") } -> "video/*"
            mimeTypes.all { it.startsWith("audio/") } -> "audio/*"
            mimeTypes.all { it == "application/pdf" } -> "application/pdf"
            else -> "*/*"
        }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uris.first())
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mime
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }
        intent.clipData = clipData
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(
                Intent.createChooser(intent, getString(R.string.share_with))
            )
            finishSelection()
        } catch (_: Throwable) {
            toast("Nenhum aplicativo disponível para compartilhar.")
        }
    }

    private fun startSelection(item: UiItem) {
        if (!item.canBeSelected) {
            showInfo(item)
            return
        }
        if (!permissionGranted) return
        selectionMode = true
        selectedKeys.clear()
        selectedKeys.add(item.key)
        ensureSelectionActionMode()
        refreshSelectionUi()
    }

    private fun toggleSelection(item: UiItem) {
        if (!item.canBeSelected) return
        if (!selectedKeys.remove(item.key)) selectedKeys.add(item.key)
        if (selectedKeys.isEmpty()) {
            finishSelection()
        } else {
            refreshSelectionUi()
        }
    }

    private fun ensureSelectionActionMode() {
        if (actionMode == null) actionMode = startSupportActionMode(selectionCallback)
    }

    private fun refreshSelectionUi() {
        adapter.updateSelection(selectionMode, selectedKeys)
        galleryAdapter.updateSelection(selectionMode, selectedKeys)
        actionMode?.title = getString(R.string.selection_title, selectedKeys.size)
        actionMode?.invalidate()
        syncSelectAllCheckbox()
    }

    private fun setAllVisibleSelection(select: Boolean) {
        if (!galleryMode) {
            syncSelectAllCheckbox()
            return
        }
        val keys = galleryVisibleKeys
        if (keys.isEmpty()) {
            syncSelectAllCheckbox()
            return
        }
        if (select) {
            selectionMode = true
            selectedKeys.addAll(keys)
        } else {
            selectedKeys.removeAll(keys.toSet())
        }
        if (selectedKeys.isEmpty()) {
            finishSelection()
            return
        }
        ensureSelectionActionMode()
        refreshSelectionUi()
    }

    private fun setDaySelection(header: GalleryRow.Header, checked: Boolean) {
        if (!galleryMode) return
        val keys = header.entryKeys
        if (keys.isEmpty()) {
            galleryAdapter.updateSelection(selectionMode, selectedKeys)
            return
        }
        if (checked) {
            selectionMode = true
            selectedKeys.addAll(keys)
        } else {
            selectedKeys.removeAll(keys.toSet())
        }
        if (selectedKeys.isEmpty()) {
            finishSelection()
            return
        }
        ensureSelectionActionMode()
        refreshSelectionUi()
    }

    private fun syncSelectAllCheckbox() {
        if (!::binding.isInitialized) return
        val keys = if (galleryMode && optimize) galleryVisibleKeys else emptyList()
        val allSelected = keys.isNotEmpty() && keys.all { selectedKeys.contains(it) }
        suppressSelectAll = true
        binding.checkSelectAll.isChecked = allSelected
        binding.checkSelectAll.isEnabled = keys.isNotEmpty()
        suppressSelectAll = false
    }

    private fun finishSelection() {
        val mode = actionMode
        actionMode = null
        selectionMode = false
        selectedKeys.clear()
        try {
            mode?.finish()
        } catch (_: Throwable) {
            // The mode may already be finishing.
        }
        adapter.updateSelection(false, emptySet())
        galleryAdapter.updateSelection(false, emptySet())
        syncSelectAllCheckbox()
    }

    private fun selectedItems(): List<UiItem> {
        if (selectedKeys.isEmpty()) return emptyList()
        val byKey = baseItems.associateBy { it.key }
        return selectedKeys.mapNotNull { byKey[it] }
    }

    private fun showRenameDialog(item: UiItem) {
        if (!item.canRename) {
            toast("Este item não pode ser renomeado.")
            return
        }
        val dialogBinding = DialogInputBinding.inflate(layoutInflater)
        dialogBinding.inputLayout.hint = getString(R.string.rename)
        dialogBinding.input.setText(item.name)
        dialogBinding.input.setSelection(dialogBinding.input.text?.length ?: 0)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                val newName = dialogBinding.input.text?.toString()?.trim().orEmpty()
                val error = validateName(newName)
                if (error != null) {
                    dialogBinding.inputLayout.error = error
                    return@setOnClickListener
                }
                dialog.dismiss()
                performRename(item, newName)
            }
            dialogBinding.input.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        dialog.show()
    }

    private fun validateName(name: String): String? {
        if (name.isBlank()) return "Informe um nome."
        if (name == "." || name == "..") return "Nome inválido."
        if (name.contains('/') || name.contains('\u0000')) return "O nome não pode conter /."
        return null
    }

    private fun performRename(item: UiItem, newName: String) {
        if (newName == item.name) return
        if (item.kind == ItemKind.VIRTUAL_FOLDER) {
            val oldPath = item.virtualPath ?: return
            if (item.isSystemFolder) return
            val parent = oldPath.substringBeforeLast('/', "")
            val newPath = "$parent/$newName"
            try {
                store.moveFolderTree(oldPath, newPath)
                if (currentVirtualPath == oldPath || currentVirtualPath.startsWith("$oldPath/")) {
                    currentVirtualPath = newPath + currentVirtualPath.removePrefix(oldPath)
                }
                finishSelection()
                render()
                toast("Pasta virtual renomeada. A árvore original não foi alterada.")
            } catch (error: Throwable) {
                toast(error.message ?: "Não foi possível renomear a pasta virtual.")
            }
            return
        }

        val realPath = item.realPath ?: return
        val source = File(realPath)
        val destination = File(source.parentFile, newName)
        if (destination.exists()) {
            toast("Já existe um item com esse nome.")
            return
        }
        val result = repo.renameReal(source, newName)
        if (result == null) {
            toast("Não foi possível renomear o item.")
            return
        }
        store.remapRealPaths(realPath, result.absolutePath)
        index = index?.let { repo.withRenamed(it, realPath, result.absolutePath) }
        val current = currentRealDir
        if (current != null &&
            (current.absolutePath == realPath || current.absolutePath.startsWith("$realPath/"))
        ) {
            currentRealDir = File(result.absolutePath + current.absolutePath.removePrefix(realPath))
        }
        finishSelection()
        render()
        toast(if (optimize) "Renomeado nas duas árvores." else "Renomeado.")
    }

    private fun confirmDelete(items: List<UiItem>) {
        val editable = items.filter { it.canDelete }
        if (editable.isEmpty()) {
            toast("Estes itens não podem ser excluídos.")
            return
        }
        val realItems = editable.filter { it.kind != ItemKind.VIRTUAL_FOLDER }
        val virtualFolders = editable.filter {
            it.kind == ItemKind.VIRTUAL_FOLDER && !it.isSystemFolder
        }
        val mediaInSelection = realItems.any { item ->
            item.category == FileCategory.IMAGES ||
                item.category == FileCategory.VIDEOS ||
                FileTypes.isImage(item.name) ||
                FileTypes.isVideo(item.name)
        }
        val message = buildString {
            if (realItems.isNotEmpty()) {
                append(realItems.size).append(' ')
                append(FileTypes.plural(realItems.size, "arquivo ou pasta real", "arquivos ou pastas reais"))
                append(" será excluído definitivamente do armazenamento e das duas árvores.")
            }
            if (virtualFolders.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(virtualFolders.size).append(' ')
                append(FileTypes.plural(virtualFolders.size, "pasta virtual", "pastas virtuais"))
                append(" será removida. Nenhum arquivo real será apagado; os arquivos movidos voltam ao local padrão.")
            }
            if (mediaInSelection) {
                append("\n\nA exclusão é feita apenas neste aparelho: fotos e vídeos já sincronizados continuam no Google Fotos.")
            }
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Excluir ${editable.size} ${FileTypes.plural(editable.size, "item", "itens")}?")
            .setMessage(message)
            .setPositiveButton(R.string.delete) { _, _ -> performDelete(editable) }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                ?.setTextColor(ContextCompat.getColor(this, R.color.danger))
        }
        dialog.show()
    }

    private fun performDelete(items: List<UiItem>) {
        var realDeleted = 0
        var virtualDeleted = 0
        var failures = 0
        val deletedVirtualRoots = ArrayList<String>()
        items.forEach { item ->
            if (item.kind == ItemKind.VIRTUAL_FOLDER) {
                val path = item.virtualPath ?: return@forEach
                if (item.isSystemFolder) {
                    failures++
                    return@forEach
                }
                try {
                    val result = store.deleteFolderTree(path)
                    virtualDeleted += result.foldersDeleted
                    deletedVirtualRoots.add(path)
                } catch (_: Throwable) {
                    failures++
                }
            } else {
                val path = item.realPath ?: return@forEach
                val file = File(path)
                // Exclusão somente da cópia local; nenhuma chamada é feita ao Google
                // Fotos, então o arquivo sincronizado permanece na conta Google.
                if (repo.deleteRecursively(file)) {
                    realDeleted++
                    store.removeMovesUnder(path)
                    index = index?.let { repo.withDeleted(it, path) }
                    val current = currentRealDir
                    if (current != null &&
                        (current.absolutePath == path || current.absolutePath.startsWith("$path/"))
                    ) {
                        currentRealDir = file.parentFile ?: storageRoots.firstOrNull()?.dir
                    }
                } else {
                    failures++
                }
            }
        }
        deletedVirtualRoots.forEach { root ->
            if (currentVirtualPath == root || currentVirtualPath.startsWith("$root/")) {
                currentVirtualPath = root.substringBeforeLast('/', "")
            }
        }
        finishSelection()
        render()
        val summary = buildString {
            if (realDeleted > 0) {
                append(realDeleted).append(' ')
                append(FileTypes.plural(realDeleted, "item real excluído", "itens reais excluídos"))
            }
            if (virtualDeleted > 0) {
                if (isNotEmpty()) append(" • ")
                append("$virtualDeleted pasta(s) virtual(is) removida(s), sem apagar arquivos")
            }
            if (failures > 0) {
                if (isNotEmpty()) append(" • ")
                append("$failures falha(s)")
            }
            if (isEmpty()) append("Nada foi excluído.")
        }
        toast(summary)
    }

    private fun moveSelection(items: List<UiItem>) {
        if (!permissionGranted) return
        if (optimize) {
            showVirtualMoveDialog(items)
        } else {
            showRealMovePicker(items)
        }
    }

    private fun showVirtualMoveDialog(items: List<UiItem>) {
        val tree = virtualTree ?: return
        val selectedFolders = items.filter {
            it.kind == ItemKind.VIRTUAL_FOLDER && !it.isSystemFolder
        }
        val selectedFiles = items.filter { it.kind != ItemKind.VIRTUAL_FOLDER }
        if (selectedFolders.isEmpty() && selectedFiles.isEmpty()) {
            toast("Selecione arquivos ou pastas virtuais para mover.")
            return
        }
        val destinations = tree.destinationFolders(
            selectedFolders.mapNotNull { it.virtualPath }
        ).filter { it.path != currentVirtualPath }
        if (destinations.isEmpty()) {
            toast("Não há outra pasta de destino disponível.")
            return
        }
        val moves = store.moves()
        val canRestore = selectedFolders.isEmpty() &&
            selectedFiles.any { it.realPath?.let { path -> moves.containsKey(path) } == true }
        val labels = ArrayList<String>()
        if (canRestore) labels.add("↩  Restaurar local original")
        destinations.forEach { folder ->
            labels.add("📁  " + folder.path.replace("/", " › "))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Mover na árvore otimizada")
            .setMessage("A organização virtual muda, mas o arquivo continua no mesmo lugar no armazenamento original.")
            .setItems(labels.toTypedArray()) { _, which ->
                if (canRestore && which == 0) {
                    val paths = selectedFiles.mapNotNull { it.realPath }
                    store.removeMoves(paths)
                    finishSelection()
                    render()
                    toast("Arquivos restaurados para o local original da árvore otimizada.")
                } else {
                    val destination = destinations[which - if (canRestore) 1 else 0].path
                    performVirtualMove(items, destination)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
    }

    private fun performVirtualMove(items: List<UiItem>, destination: String) {
        var filesMoved = 0
        var foldersMoved = 0
        var failures = 0
        items.forEach { item ->
            when (item.kind) {
                ItemKind.VIRTUAL_FOLDER -> {
                    val oldPath = item.virtualPath ?: return@forEach
                    if (item.isSystemFolder) return@forEach
                    val newPath = "$destination/${item.name}"
                    try {
                        foldersMoved += store.moveFolderTree(oldPath, newPath)
                        if (currentVirtualPath == oldPath || currentVirtualPath.startsWith("$oldPath/")) {
                            currentVirtualPath = newPath + currentVirtualPath.removePrefix(oldPath)
                        }
                    } catch (_: Throwable) {
                        failures++
                    }
                }
                ItemKind.VIRTUAL_FILE -> {
                    val realPath = item.realPath ?: return@forEach
                    try {
                        val file = item.file
                        if (file != null && destination == VirtualTree.defaultDestination(file)) {
                            store.removeMoves(listOf(realPath))
                        } else {
                            store.setMove(realPath, destination)
                        }
                        filesMoved++
                    } catch (_: Throwable) {
                        failures++
                    }
                }
                else -> Unit
            }
        }
        finishSelection()
        render()
        val summary = buildString {
            append(filesMoved).append(' ')
            append(FileTypes.plural(filesMoved, "arquivo", "arquivos"))
            append(" e ").append(foldersMoved).append(' ')
            append(FileTypes.plural(foldersMoved, "pasta", "pastas"))
            append(" reorganizados na árvore otimizada")
            if (failures > 0) append(" • $failures falha(s)")
            append(". Nada foi movido no armazenamento original.")
        }
        toast(summary)
    }

    private fun showRealMovePicker(items: List<UiItem>) {
        val sources = items.mapNotNull { it.realPath?.let(::File) }
        if (sources.isEmpty()) return
        val rootPaths = (if (index != null) index!!.roots else storageRoots)
            .map { it.dir.absolutePath }.toSet()
        var pickDir = currentRealDir ?: sources.first().parentFile ?: return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
        }
        val pathView = TextView(this).apply {
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink_soft))
            setPadding(0, 0, 0, dp(6))
        }
        val listView = ListView(this)
        container.addView(
            pathView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        container.addView(
            listView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300))
        )

        fun fill(dir: File) {
            pickDir = dir
            pathView.text = dir.absolutePath
            val entries = ArrayList<Pair<String, File>>()
            val parent = dir.parentFile
            if (dir.absolutePath !in rootPaths && parent != null && parent.absolutePath != "/") {
                entries.add("↩  .." to parent)
            }
            repo.listRealDirectory(dir)
                .filter { it.isDirectory }
                .forEach { entries.add("📁  ${it.name}" to it) }
            listView.adapter = ArrayAdapter(
                this,
                android.R.layout.simple_list_item_1,
                entries.map { it.first }
            )
            listView.setOnItemClickListener { _, _, position, _ -> fill(entries[position].second) }
        }
        fill(pickDir)

        MaterialAlertDialogBuilder(this)
            .setTitle("Mover para…")
            .setView(container)
            .setPositiveButton(R.string.move_here) { _, _ -> performRealMove(sources, pickDir) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun performRealMove(sources: List<File>, destinationDir: File) {
        if (!destinationDir.exists() || !destinationDir.isDirectory) {
            toast("A pasta de destino não está disponível.")
            return
        }
        val conflicts = ArrayList<String>()
        sources.forEach { source ->
            val destination = File(destinationDir, source.name)
            when {
                source.parentFile?.absolutePath == destinationDir.absolutePath ->
                    conflicts.add("“${source.name}” já está nessa pasta.")
                destination.exists() ->
                    conflicts.add("Já existe “${source.name}” no destino.")
                source.isDirectory &&
                    (destinationDir.absolutePath == source.absolutePath ||
                        destinationDir.absolutePath.startsWith("${source.absolutePath}/")) ->
                    conflicts.add("“${source.name}” não pode ser movida para dentro dela mesma.")
            }
        }
        if (conflicts.isNotEmpty()) {
            toast(conflicts.first())
            return
        }
        var moved = 0
        var failures = 0
        sources.forEach { source ->
            val oldPath = source.absolutePath
            val result = repo.moveReal(source, destinationDir)
            if (result == null) {
                failures++
                return@forEach
            }
            moved++
            store.remapRealPaths(oldPath, result.absolutePath)
            index = index?.let { repo.withRenamed(it, oldPath, result.absolutePath) }
            val current = currentRealDir
            if (current != null &&
                (current.absolutePath == oldPath || current.absolutePath.startsWith("$oldPath/"))
            ) {
                currentRealDir = File(result.absolutePath + current.absolutePath.removePrefix(oldPath))
            }
        }
        finishSelection()
        render()
        val summary = buildString {
            append(moved).append(' ')
            append(FileTypes.plural(moved, "item movido", "itens movidos"))
            if (failures > 0) append(" • $failures falha(s)")
            append(" no armazenamento original.")
        }
        toast(summary)
    }

    private fun showNewFolderDialog() {
        if (!permissionGranted) {
            requestStorageAccess()
            return
        }
        val parentVirtual = currentVirtualPath
        val parentReal = currentRealDir
        if (optimize && parentVirtual.isEmpty()) {
            toast("Abra uma categoria para criar uma pasta virtual.")
            return
        }
        if (optimize && parentVirtual.isNotEmpty()) {
            val tree = virtualTree
            if (tree == null || tree.folder(parentVirtual) == null) {
                toast("Pasta de destino indisponível.")
                return
            }
            if (tree.isConversationFolder(parentVirtual)) {
                toast("Não é possível criar pastas dentro de Conversas.")
                return
            }
        }
        if (!optimize && parentReal == null) {
            toast("Pasta de destino indisponível.")
            return
        }

        val dialogBinding = DialogInputBinding.inflate(layoutInflater)
        dialogBinding.inputLayout.hint = getString(R.string.new_folder)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (optimize) "Nova pasta virtual" else getString(R.string.new_folder))
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.create, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val name = dialogBinding.input.text?.toString()?.trim().orEmpty()
                val error = validateName(name)
                if (error != null) {
                    dialogBinding.inputLayout.error = error
                    return@setOnClickListener
                }
                dialog.dismiss()
                if (optimize) {
                    try {
                        val created = store.createFolder(parentVirtual, name)
                        navigateVirtual(created)
                        toast("Pasta virtual criada. Nenhum arquivo real foi duplicado.")
                    } catch (exception: Throwable) {
                        toast(exception.message ?: "Não foi possível criar a pasta virtual.")
                    }
                } else {
                    val parent = parentReal ?: return@setOnClickListener
                    val folder = File(parent, name)
                    if (folder.exists()) {
                        toast("Já existe um item com esse nome.")
                    } else if (folder.mkdirs()) {
                        navigateReal(folder)
                        toast("Pasta criada.")
                    } else {
                        toast("Não foi possível criar a pasta.")
                    }
                }
            }
            dialogBinding.input.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        dialog.show()
    }

    private fun showInfo(item: UiItem) {
        val category = item.category?.folderName ?: "—"
        val message = buildString {
            when (item.kind) {
                ItemKind.VIRTUAL_FOLDER -> {
                    append("Pasta da árvore otimizada")
                    append("\nCaminho virtual: ").append(item.virtualPath)
                    val tree = virtualTree
                    if (tree != null) {
                        append("\nItens: ").append(tree.count(item.virtualPath.orEmpty()))
                        append("\nTamanho total: ").append(FileTypes.formatSize(tree.size(item.virtualPath.orEmpty())))
                    }
                    if (item.isSystemFolder) {
                        append("\n\nEsta pasta é criada automaticamente pela árvore otimizada.")
                    } else {
                        append("\n\nEsta pasta existe apenas na árvore otimizada. Ela não existe no armazenamento original e não duplica arquivos.")
                    }
                }
                ItemKind.REAL_FOLDER -> {
                    append("Pasta real")
                    append("\nCaminho: ").append(item.realPath)
                    val file = item.realPath?.let(::File)
                    if (file != null) {
                        append("\nItens: ").append(repo.listRealDirectory(file).size)
                    }
                }
                ItemKind.REAL_FILE -> {
                    append("Arquivo real")
                    append("\nCaminho: ").append(item.realPath)
                    append("\nTamanho: ").append(FileTypes.formatSize(item.size))
                    append("\nModificado: ").append(FileTypes.formatDate(item.lastModified))
                    append("\nTipo: ").append(FileTypes.mimeOf(item.name))
                }
                ItemKind.VIRTUAL_FILE -> {
                    append("Arquivo real (exibido na árvore otimizada)")
                    append("\nCaminho original: ").append(item.realPath)
                    append("\nLocal na árvore otimizada: ").append(item.virtualPath)
                    append("\nCategoria: ").append(category)
                    append("\nTamanho: ").append(FileTypes.formatSize(item.size))
                    append("\nModificado: ").append(FileTypes.formatDate(item.lastModified))
                    append("\nTipo: ").append(FileTypes.mimeOf(item.name))
                    if (item.isVirtuallyMoved) {
                        append("\n\nO arquivo foi reorganizado apenas virtualmente. O local original não foi alterado.")
                    }
                    append("\n\nRenomear ou excluir afeta as duas árvores.")
                }
            }
        }
        val textView = TextView(this).apply {
            text = message
            setPadding(dp(22), dp(6), dp(22), dp(6))
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            setTextIsSelectable(true)
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(item.name)
            .setView(textView)
            .setPositiveButton(R.string.close, null)
        if (item.realPath != null) {
            builder.setNeutralButton("Copiar caminho") { _, _ ->
                copyToClipboard(item.realPath)
            }
        }
        builder.show()
    }

    /**
     * Android does not expose a public "file manager" role on every version, so the
     * app checks both the OEM role and the preferred folder handler. If it is not the
     * default yet, it asks the user as soon as the app is opened.
     */
    private fun maybeAskDefaultFileManager() {
        if (defaultManagerPromptShown) return
        if (!permissionGranted) return
        if (!supportsDefaultFileManager()) return
        if (prefs.getBoolean(KEY_DO_NOT_ASK_DEFAULT_MANAGER, false)) return
        if (isDefaultFileManager()) return
        defaultManagerPromptShown = true
        requestDefaultFileManager()
    }

    /**
     * Only recent/OEM Android builds expose a role for a custom default file manager.
     * On stock Android (including API 34) the role does not exist, so asking the user
     * would lead to a non-existent permission; in that case the dialog is suppressed.
     */
    private fun supportsDefaultFileManager(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            val roleManager = getSystemService(RoleManager::class.java) ?: return false
            roleManager.isRoleAvailable(ROLE_FILE_MANAGER)
        } catch (_: Throwable) {
            false
        }
    }

    private fun isDefaultFileManager(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val roleManager = getSystemService(RoleManager::class.java)
                if (roleManager != null &&
                    roleManager.isRoleAvailable(ROLE_FILE_MANAGER) &&
                    roleManager.isRoleHeld(ROLE_FILE_MANAGER)
                ) {
                    return true
                }
            } catch (_: Throwable) {
                // Some OEMs expose the role but reject the query.
            }
        }
        val filters = ArrayList<IntentFilter>()
        val components = ArrayList<ComponentName>()
        try {
            @Suppress("DEPRECATION")
            packageManager.getPreferredActivities(filters, components, packageName)
        } catch (_: Throwable) {
            return false
        }
        val folderMimes = listOf(
            "resource/folder",
            "vnd.android.document/directory",
            "inode/directory"
        )
        for (index in components.indices) {
            if (components[index].packageName != packageName) continue
            val filter = filters.getOrNull(index) ?: continue
            if (!filter.hasAction(Intent.ACTION_VIEW)) continue
            if (folderMimes.any { mime -> filter.hasDataType(mime) }) return true
        }
        return false
    }

    private fun requestDefaultFileManager() {
        val dialogBinding = DialogDefaultManagerBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.default_file_manager)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.open_settings) { _, _ -> launchDefaultAppsSettings() }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnDismissListener {
            if (dialogBinding.checkNeverAsk.isChecked) {
                prefs.edit().putBoolean(KEY_DO_NOT_ASK_DEFAULT_MANAGER, true).apply()
            }
        }
        dialog.show()
    }

    private fun launchDefaultAppsSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val roleManager = getSystemService(RoleManager::class.java)
                if (roleManager != null &&
                    roleManager.isRoleAvailable(ROLE_FILE_MANAGER) &&
                    !roleManager.isRoleHeld(ROLE_FILE_MANAGER)
                ) {
                    startActivity(roleManager.createRequestRoleIntent(ROLE_FILE_MANAGER))
                    return
                }
            } catch (_: Throwable) {
                // Fall through to the regular Android settings.
            }
        }
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            ),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: Throwable) {
                // Try the next settings screen.
            }
        }
        toast("Não foi possível abrir as configurações do Android.")
    }

    private fun showAbout() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Amarelo Search 1.8.0")
            .setMessage(
                "Gerenciador de arquivos com uma árvore otimizada.\n\n" +
                    "• Marque “Otimizar árvore de arquivos” para ver apenas Imagens, Vídeos, Documentos, Áudios e Outros conteúdos.\n" +
                    "• Marque “Exibir como galeria” para ver somente fotos, vídeos, GIFs e figurinhas recebidos ou baixados, agrupados por data e origem (WhatsApp, Telegram, Downloads, Bluetooth…). Documentos, áudios e outros conteúdos ficam apenas na árvore otimizada.\n" +
                    "• A galeria exibe as mídias em mosaico justificado, com miniaturas quadradas e retangulares (verticais e horizontais) de tamanhos variados, algumas em destaque, sem margens, cantos arredondados, contorno nem sombra entre os cartões, preservando a pré-visualização real de cada arquivo.\n" +
                    "• Na galeria, “Selecionar tudo” marca todas as mídias exibidas e cada data tem “Selecionar todos”. Os cartões não se deslocam ao serem selecionados.\n" +
                    "• Sincronização com o Google Fotos: conecte uma conta Google do aparelho. Para cada mídia, o app pesquisa se aquele arquivo exato já foi entregue ao Google Fotos nessa conta (por impressão digital de caminho, tamanho e modificação). Só então mostra “Sincronizado”; sem essa confirmação, mostra “Não verificado”, nunca “Não sincronizado”. “Sincronizar agora” envia todas as mídias não verificadas ao Google Fotos. O Android não expõe o estado interno de backup/upload do Google Fotos, então o app não consulta a nuvem e avisa isso na própria galeria.\n" +
                    "• Exclusões feitas no Amarelo Search apagam somente a cópia do aparelho; nada é apagado da sua conta do Google Fotos.\n" +
                    "• A galeria tem filtros por tipo (imagens e vídeos) e busca por nome ou origem.\n" +
                    "• Toque em um arquivo para abrir o visualizador interno de fotos (com zoom), vídeos, áudios, PDFs e textos.\n" +
                    "• Selecione vários arquivos e use “Compartilhar” para enviar todos de uma vez ao WhatsApp, e-mail etc.\n" +
                    "• “Outros conteúdos” mostra apenas arquivos do usuário; dados de sistema e de apps ficam ocultos.\n" +
                    "• Imagens e vídeos aparecem com miniatura.\n" +
                    "• Na pasta Imagens, “Selecionar imagens que não são fotos” e “Selecionar figurinhas” funcionam como filtros: só os arquivos identificados ficam visíveis, e o restante é ocultado.\n" +
                    "• Na pasta Vídeos, “Selecionar gifs” mostra apenas os GIFs do WhatsApp (salvos como vídeo).\n" +
                    "• Na galeria, “Selecionar gifs e figurinhas” reúne os dois tipos. Toque de novo no botão ativo para limpar o filtro.\n" +
                    "• A galeria também oferece “Excluir arquivos webp” e “Excluir arquivos .opus”, com confirmação, quantidade e tamanho total.\n" +
                    "• Na pasta Imagens, “Excluir arquivos webp” apaga definitivamente todos os arquivos .webp, após confirmação.\n" +
                    "• O Amarelo Search também aparece no seletor de arquivos do Android (Abrir, Anexar, Escolher foto) como provedor de documentos, permitindo navegar pelas pastas do aparelho dentro de outros apps.\n" +
                    "• Em versões do Android que permitem definir um gerenciador de arquivos padrão, se o app ainda não for o padrão, ele pergunta ao abrir e oferece a opção “Não perguntar novamente”. O Android não permite que um app se imponha como único seletor: o usuário escolhe o Amarelo Search na lista ou define o padrão nas configurações.\n" +
                    "• Os áudios de apps de conversa ficam em Áudios › Conversas.\n" +
                    "• A árvore otimizada mostra apenas conteúdo do usuário: arquivos de sistema e dados privados de apps (bancos, configurações, caches, backups e chaves) são ocultados.\n" +
                    "• A árvore otimizada guarda somente referências: nenhum arquivo é copiado ou duplicado.\n" +
                    "• Mover dentro da árvore otimizada não altera o local original.\n" +
                    "• Renomear e excluir afetam o arquivo real nas duas árvores.\n\n" +
                    "O Amarelo Search não acessa a internet; ao sincronizar, os arquivos são entregues ao app Google Fotos instalado no aparelho, que decide o envio à nuvem."
            )
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun showStoragePicker() {
        val roots = (if (index != null) index!!.roots else storageRoots)
            .ifEmpty { storageRoots }
        if (roots.isEmpty()) {
            toast("Nenhum armazenamento disponível. Conceda o acesso aos arquivos.")
            return
        }
        val labels = roots.map { "${it.label}\n${it.dir.absolutePath}" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.storages)
            .setItems(labels) { _, which ->
                if (optimize) {
                    toast("A árvore otimizada já reúne todos os armazenamentos.")
                } else {
                    navigateReal(roots[which].dir)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun refreshAll() {
        if (!permissionGranted) {
            requestStorageAccess()
            return
        }
        finishSelection()
        storageRoots = runCatching { repo.storageRoots() }.getOrDefault(storageRoots)
        index = null
        ensureIndex(force = true) { render() }
    }

    private fun isInImagesFolder(): Boolean =
        optimize && !galleryMode && currentVirtualPath == FileCategory.IMAGES.folderName

    private fun isInVideosFolder(): Boolean =
        optimize && !galleryMode && currentVirtualPath == FileCategory.VIDEOS.folderName

    /**
     * "Selecionar..." buttons work as filters: only the matching files stay visible and
     * everything else is hidden. Clicking the active button again clears the filter.
     */
    private fun updateImageTools() {
        val images = isInImagesFolder()
        val videos = isInVideosFolder()
        val gallery = optimize && galleryMode

        binding.imageTools.isVisible = images || videos || gallery
        binding.selectNonPhotos.isVisible = images
        binding.selectStickers.isVisible = images
        binding.deleteWebp.isVisible = images || gallery
        binding.selectGifs.isVisible = videos
        binding.selectGifsStickers.isVisible = gallery
        binding.deleteOpus.isVisible = gallery

        setFilterButtonState(
            binding.selectNonPhotos,
            mediaFilter == MediaFilter.NON_PHOTO,
            R.string.select_non_photos
        )
        setFilterButtonState(
            binding.selectStickers,
            mediaFilter == MediaFilter.STICKERS,
            R.string.select_stickers
        )
        setFilterButtonState(
            binding.selectGifs,
            mediaFilter == MediaFilter.GIFS,
            R.string.select_gifs
        )
        setFilterButtonState(
            binding.selectGifsStickers,
            mediaFilter == MediaFilter.GIFS_AND_STICKERS,
            R.string.select_gifs_stickers
        )
    }

    private fun setFilterButtonState(button: MaterialButton, active: Boolean, labelRes: Int) {
        val label = getString(labelRes)
        button.text = if (active) "✓  $label" else label
        button.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (active) R.color.amarelo_soft else R.color.paper)
        )
        button.strokeColor = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (active) R.color.amarelo_dark else R.color.line)
        )
    }

    private fun resetMediaFilter() {
        mediaFilter = MediaFilter.NONE
        mediaFilterGeneration++
        nonPhotoScanning = false
        if (::binding.isInitialized) {
            binding.selectNonPhotos.isEnabled = true
            updateImageTools()
        }
    }

    private fun toggleNonPhotoFilter() {
        if (!permissionGranted || !isInImagesFolder()) return
        if (mediaFilter == MediaFilter.NON_PHOTO) {
            mediaFilter = MediaFilter.NONE
            updateImageTools()
            applyFilterAndSubmit()
            return
        }
        val activeIndex = index
        if (activeIndex == null) {
            toast("Aguarde a indexação dos arquivos.")
            return
        }
        if (nonPhotoPathsIndex === activeIndex && nonPhotoPaths.isNotEmpty()) {
            mediaFilter = MediaFilter.NON_PHOTO
            updateImageTools()
            applyFilterAndSubmit()
            return
        }

        val candidates = baseItems.filter {
            it.kind == ItemKind.VIRTUAL_FILE && it.file != null && FileTypes.isImage(it.name)
        }
        if (candidates.isEmpty()) {
            toast("Nenhuma imagem nesta pasta para analisar.")
            return
        }

        val generation = ++mediaFilterGeneration
        nonPhotoScanning = true
        binding.selectNonPhotos.isEnabled = false
        showProgress("Analisando imagens… 0/${candidates.size}")

        Thread {
            val matches = HashSet<String>(candidates.size)
            candidates.forEachIndexed { position, item ->
                val file = item.file
                if (file != null && ImageClassifier.isNonPhoto(file)) {
                    matches.add(file.path)
                }
                publishNonPhotoProgress(generation, position + 1, candidates.size)
            }
            runOnUiThread {
                if (generation != mediaFilterGeneration) return@runOnUiThread
                nonPhotoScanning = false
                hideProgress()
                binding.selectNonPhotos.isEnabled = true
                nonPhotoPaths = matches
                nonPhotoPathsIndex = activeIndex
                if (!isInImagesFolder()) {
                    render()
                    return@runOnUiThread
                }
                if (matches.isEmpty()) {
                    toast("Nenhuma imagem que não seja foto foi encontrada.")
                    render()
                    return@runOnUiThread
                }
                mediaFilter = MediaFilter.NON_PHOTO
                updateImageTools()
                applyFilterAndSubmit()
                toast(
                    "${matches.size} " +
                        FileTypes.plural(matches.size, "imagem em exibição", "imagens em exibição") + "."
                )
            }
        }.start()
    }

    private fun toggleStickerFilter() {
        if (!permissionGranted || !isInImagesFolder()) return
        if (mediaFilter == MediaFilter.STICKERS) {
            mediaFilter = MediaFilter.NONE
            updateImageTools()
            applyFilterAndSubmit()
            return
        }
        val matches = baseItems.count {
            val path = it.realPath
            path != null && FileTypes.isSticker(path, it.name)
        }
        if (matches == 0) {
            toast("Nenhuma figurinha foi encontrada nesta pasta.")
            return
        }
        mediaFilter = MediaFilter.STICKERS
        updateImageTools()
        applyFilterAndSubmit()
        toast("$matches ${FileTypes.plural(matches, "figurinha em exibição", "figurinhas em exibição")}.")
    }

    private fun toggleGifFilter() {
        if (!permissionGranted || !isInVideosFolder()) return
        if (mediaFilter == MediaFilter.GIFS) {
            mediaFilter = MediaFilter.NONE
            updateImageTools()
            applyFilterAndSubmit()
            return
        }
        val matches = baseItems.count {
            val path = it.realPath
            path != null && FileTypes.isGif(path, it.name)
        }
        if (matches == 0) {
            toast("Nenhum gif foi encontrado nesta pasta.")
            return
        }
        mediaFilter = MediaFilter.GIFS
        updateImageTools()
        applyFilterAndSubmit()
        toast("$matches ${FileTypes.plural(matches, "gif em exibição", "gifs em exibição")}.")
    }

    private fun toggleGalleryMediaFilter() {
        if (!permissionGranted || !optimize || !galleryMode) return
        if (mediaFilter == MediaFilter.GIFS_AND_STICKERS) {
            mediaFilter = MediaFilter.NONE
            updateImageTools()
            applyFilterAndSubmit()
            return
        }
        val matches = index?.files?.count {
            FileTypes.isGifOrSticker(it.path, it.name)
        } ?: 0
        if (matches == 0) {
            toast("Nenhum gif ou figurinha foi encontrado.")
            return
        }
        mediaFilter = MediaFilter.GIFS_AND_STICKERS
        updateImageTools()
        applyFilterAndSubmit()
        toast(
            "$matches " +
                FileTypes.plural(matches, "gif/figurinha em exibição", "gifs/figurinhas em exibição") + "."
        )
    }

    private fun applyMediaFilter(items: List<UiItem>): List<UiItem> {
        if (mediaFilter == MediaFilter.NONE) return items
        return items.filter { item ->
            val path = item.realPath ?: return@filter false
            when (mediaFilter) {
                MediaFilter.NONE -> true
                MediaFilter.NON_PHOTO -> path in nonPhotoPaths
                MediaFilter.STICKERS -> FileTypes.isSticker(path, item.name)
                MediaFilter.GIFS -> FileTypes.isGif(path, item.name)
                MediaFilter.GIFS_AND_STICKERS -> FileTypes.isGifOrSticker(path, item.name)
            }
        }
    }

    private fun publishNonPhotoProgress(generation: Int, done: Int, total: Int) {
        val now = SystemClock.elapsedRealtime()
        if (done != total && now - lastProgressUpdate < 160) return
        lastProgressUpdate = now
        mainHandler.post {
            if (nonPhotoScanning && generation == mediaFilterGeneration) {
                binding.progressText.text = "Analisando imagens… $done/$total"
            }
        }
    }

    /**
     * Deletes every .webp image found in the index. Shown inside "Imagens" and in the
     * gallery. The action is irreversible, so the user must confirm first.
     */
    private fun confirmDeleteWebp() {
        val allowed = galleryMode ||
            (optimize && !galleryMode && currentVirtualPath == FileCategory.IMAGES.folderName)
        if (!allowed) return
        confirmDeleteExtension("webp")
    }

    /** Deletes every .opus audio found in the index; available in gallery mode. */
    private fun confirmDeleteOpus() {
        if (!galleryMode) return
        confirmDeleteExtension("opus")
    }

    private fun confirmDeleteExtension(extension: String) {
        if (!permissionGranted) return
        val activeIndex = index
        if (activeIndex == null) {
            toast("Aguarde a indexação dos arquivos.")
            return
        }
        val candidates = activeIndex.files.filter {
            FileTypes.extensionOf(it.name) == extension
        }
        if (candidates.isEmpty()) {
            toast("Nenhum arquivo .$extension foi encontrado.")
            return
        }
        val totalSize = candidates.sumOf { it.size }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(
                "Excluir ${candidates.size} " +
                    FileTypes.plural(
                        candidates.size,
                        "arquivo .$extension",
                        "arquivos .$extension"
                    ) + "?"
            )
            .setMessage(
                "Todos os arquivos .$extension (${FileTypes.formatSize(totalSize)}) serão " +
                    "excluídos definitivamente do armazenamento original e das duas árvores. " +
                    "Esta ação não pode ser desfeita." +
                    if (extension == "webp") {
                        "\n\nA exclusão é feita apenas neste aparelho: as imagens já " +
                            "sincronizadas continuam no Google Fotos."
                    } else {
                        ""
                    }
            )
            .setPositiveButton(R.string.delete) { _, _ ->
                performDeleteExtension(candidates, extension)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                ?.setTextColor(ContextCompat.getColor(this, R.color.danger))
        }
        dialog.show()
    }

    private fun performDeleteExtension(candidates: List<IndexedFile>, extension: String) {
        finishSelection()
        val total = candidates.size
        showProgress("Excluindo arquivos .$extension… 0/$total")
        Thread {
            var deleted = 0
            var failures = 0
            var removedBytes = 0L
            val removedPaths = ArrayList<String>(total)
            candidates.forEachIndexed { position, file ->
                val target = File(file.path)
                // Exclusão somente da cópia local; o Google Fotos não é acionado.
                val success = !target.exists() || repo.deleteRecursively(target)
                if (success) {
                    removedPaths.add(file.path)
                    deleted++
                    removedBytes += file.size
                } else {
                    failures++
                }
                if (position % 20 == 0 || position == total - 1) {
                    val done = position + 1
                    mainHandler.post {
                        binding.progressText.text =
                            "Excluindo arquivos .$extension… $done/$total"
                    }
                }
            }
            runOnUiThread {
                removedPaths.forEach { path ->
                    store.removeMovesUnder(path)
                    index = index?.let { repo.withDeleted(it, path) }
                }
                nonPhotoPaths = emptySet()
                nonPhotoPathsIndex = null
                hideProgress()
                render()
                val summary = buildString {
                    append(deleted).append(' ')
                    append(
                        FileTypes.plural(
                            deleted,
                            "arquivo .$extension excluído",
                            "arquivos .$extension excluídos"
                        )
                    )
                    if (removedBytes > 0) {
                        append(" (").append(FileTypes.formatSize(removedBytes)).append(')')
                    }
                    if (failures > 0) append(" • $failures falha(s)")
                }
                toast(summary)
            }
        }.start()
    }

    private fun updateSyncUi() {
        if (!::binding.isInitialized) return
        val gallery = optimize && galleryMode
        binding.gallerySyncBar.isVisible = gallery
        binding.checkSelectAll.isVisible = gallery
        if (!gallery) return
        val snapshot = syncSnapshot
        val allMedia = index?.files
            ?.filter { Gallery.isVisibleInGallery(it) && googlePhotosSync.isMedia(it) }
            .orEmpty()
        val confirmedCount = if (snapshot == null) {
            0
        } else {
            allMedia.count { snapshot.stateFor(it) == GooglePhotosSync.State.SYNCED }
        }
        val unverifiedCount = allMedia.size - confirmedCount
        val unverifiedLabel = if (unverifiedCount == 1) {
            "mídia não verificada"
        } else {
            "mídias não verificadas"
        }
        val allConfirmedLabel = if (allMedia.size == 1) {
            "1 mídia confirmada"
        } else {
            "Todas as ${allMedia.size} mídias confirmadas"
        }
        val account = snapshot?.connectedAccount
        binding.syncSummary.text = when {
            snapshot == null -> "Verificando as mídias da galeria com o Google Fotos…"
            allMedia.isEmpty() -> "Nenhuma foto ou vídeo na galeria para sincronizar."
            account == null -> {
                "$unverifiedCount $unverifiedLabel • Conecte sua conta Google para verificar e sincronizar"
            }
            !snapshot.googlePhotosInstalled -> when {
                unverifiedCount == 0 -> "$allConfirmedLabel na conta $account"
                confirmedCount == 0 ->
                    "$unverifiedCount $unverifiedLabel • Google Fotos não instalado"
                else ->
                    "$confirmedCount de ${allMedia.size} confirmadas • " +
                        "$unverifiedCount $unverifiedLabel • Google Fotos não instalado"
            }
            unverifiedCount == 0 -> "$allConfirmedLabel na conta $account"
            confirmedCount == 0 -> "$unverifiedCount $unverifiedLabel • $account"
            else ->
                "$confirmedCount de ${allMedia.size} confirmadas • " +
                    "$unverifiedCount $unverifiedLabel • $account"
        }
        binding.syncNote.isVisible = snapshot != null && allMedia.isNotEmpty()
        binding.syncNow.isVisible = snapshot != null && unverifiedCount > 0
        binding.connectGoogle.isVisible =
            snapshot != null && allMedia.isNotEmpty() && snapshot.googlePhotosInstalled
        binding.connectGoogle.setText(
            if (account == null) R.string.connect_google_account else R.string.switch_google_account
        )
    }

    private fun unverifiedMediaFiles(): List<IndexedFile> {
        val snapshot = syncSnapshot ?: return emptyList()
        val activeIndex = index ?: return emptyList()
        return activeIndex.files.filter { file ->
            Gallery.isVisibleInGallery(file) &&
                googlePhotosSync.isMedia(file) &&
                snapshot.stateFor(file) == GooglePhotosSync.State.UNVERIFIED
        }
    }

    private fun refreshSyncSnapshotAsync() {
        if (index == null) return
        Thread {
            val snapshot = runCatching { googlePhotosSync.buildSnapshot() }.getOrNull() ?: return@Thread
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                syncSnapshot = snapshot
                if (optimize && galleryMode) applyFilterAndSubmit() else updateSyncUi()
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun launchGoogleAccountPicker() {
        val intent = try {
            AccountManager.newChooseAccountIntent(
                null,
                null,
                arrayOf(GooglePhotosSync.GOOGLE_ACCOUNT_TYPE),
                false,
                getString(R.string.google_account_prompt),
                null,
                null,
                null
            )
        } catch (_: Throwable) {
            null
        }
        if (intent != null) {
            try {
                googleAccountLauncher.launch(intent)
                return
            } catch (_: Throwable) {
                // Falls back to the system "add account" screen below.
            }
        }
        pendingSyncAfterConnect = false
        try {
            startActivity(
                Intent(Settings.ACTION_ADD_ACCOUNT).putExtra(
                    Settings.EXTRA_ACCOUNT_TYPES,
                    arrayOf(GooglePhotosSync.GOOGLE_ACCOUNT_TYPE)
                )
            )
        } catch (_: Throwable) {
            toast("Não foi possível abrir a escolha de conta Google.")
        }
    }

    private fun syncPendingMedia() {
        if (!permissionGranted) return
        val snapshot = syncSnapshot
        if (snapshot == null) {
            toast("Aguarde a indexação dos arquivos.")
            return
        }
        val files = unverifiedMediaFiles()
        if (files.isEmpty()) {
            toast("Nada pendente: todas as mídias já foram confirmadas.")
            updateSyncUi()
            return
        }
        if (!snapshot.googlePhotosInstalled) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Google Fotos não instalado")
                .setMessage(
                    "Para sincronizar ${files.size} " +
                        FileTypes.plural(files.size, "arquivo", "arquivos") +
                        " com o Google Fotos, instale o aplicativo."
                )
                .setPositiveButton("Abrir Play Store") { _, _ -> openGooglePhotosStore() }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        if (snapshot.connectedAccount == null) {
            // Conecta primeiro à conta Google e, ao voltar do seletor, sincroniza todas as
            // mídias pendentes de uma vez.
            pendingSyncAfterConnect = true
            launchGoogleAccountPicker()
            return
        }

        val uris = ArrayList<Uri>(files.size)
        val mimeTypes = HashSet<String>()
        var clipData: ClipData? = null
        files.forEach { file ->
            val real = File(file.path)
            if (!real.exists() || !real.isFile) return@forEach
            try {
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", real)
                uris.add(uri)
                mimeTypes.add(file.mime.ifBlank { FileTypes.mimeOf(file.name) })
                val item = ClipData.newRawUri(file.name, uri)
                val current = clipData
                if (current == null) {
                    clipData = item
                } else {
                    for (index in 0 until item.itemCount) current.addItem(item.getItemAt(index))
                }
            } catch (_: Throwable) {
                // Skip files that cannot be exposed through the provider.
            }
        }
        if (uris.isEmpty()) {
            toast("Não foi possível preparar os arquivos para sincronizar.")
            return
        }
        val mime = when {
            mimeTypes.size == 1 -> mimeTypes.first()
            mimeTypes.all { it.startsWith("image/") } -> "image/*"
            mimeTypes.all { it.startsWith("video/") } -> "video/*"
            else -> "*/*"
        }
        val sendIntent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uris.first())
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mime
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }
        sendIntent.clipData = clipData
        sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        sendIntent.setPackage(GooglePhotosSync.GOOGLE_PHOTOS_PACKAGE)
        try {
            MediaScannerConnection.scanFile(
                this,
                files.map { it.path }.toTypedArray(),
                null,
                null
            )
            startActivity(sendIntent)
        } catch (_: Throwable) {
            val launch = packageManager.getLaunchIntentForPackage(GooglePhotosSync.GOOGLE_PHOTOS_PACKAGE)
            if (launch != null) {
                try {
                    startActivity(launch)
                } catch (_: Throwable) {
                    toast("Não foi possível abrir o Google Fotos.")
                    return
                }
                toast("Abra o backup do Google Fotos para sincronizar os arquivos.")
            } else {
                toast("Não foi possível abrir o Google Fotos.")
            }
            return
        }
        val markers = googlePhotosSync.markSynced(files)
        syncSnapshot = syncSnapshot?.copy(markedSynced = markers)
            ?: runCatching { googlePhotosSync.buildSnapshot() }.getOrNull()
        awaitingGooglePhotosReturn = true
        applyFilterAndSubmit()
        toast(
            "${files.size} " +
                FileTypes.plural(files.size, "arquivo enviado", "arquivos enviados") +
                " ao Google Fotos para sincronização."
        )
    }

    private fun openGooglePhotosStore() {
        val packageName = GooglePhotosSync.GOOGLE_PHOTOS_PACKAGE
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")))
        } catch (_: Throwable) {
            try {
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=$packageName")
                    )
                )
            } catch (_: Throwable) {
                toast("Não foi possível abrir a loja de aplicativos.")
            }
        }
    }

    private fun ensureIndex(force: Boolean, then: () -> Unit) {
        if (!force && index != null) {
            then()
            return
        }
        if (!permissionGranted) return
        if (scanning) {
            afterScan = then
            return
        }
        scanning = true
        val generation = ++scanGeneration
        afterScan = then
        showProgress("Indexando arquivos…")
        Thread {
            val built = try {
                repo.buildIndex { count -> publishProgress(count) }
            } catch (_: Throwable) {
                null
            }
            val snapshot = if (built != null) {
                runCatching { googlePhotosSync.buildSnapshot() }.getOrNull()
            } else {
                null
            }
            runOnUiThread {
                if (generation != scanGeneration) return@runOnUiThread
                scanning = false
                hideProgress()
                if (built == null) {
                    toast("Não foi possível indexar os arquivos.")
                    val callback = afterScan
                    afterScan = null
                    (callback ?: { render() }).invoke()
                } else {
                    index = built
                    syncSnapshot = snapshot
                    nonPhotoPaths = emptySet()
                    nonPhotoPathsIndex = null
                    val callback = afterScan
                    afterScan = null
                    (callback ?: { render() }).invoke()
                }
            }
        }.start()
    }

    private fun publishProgress(count: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastProgressUpdate < 180) return
        lastProgressUpdate = now
        mainHandler.post {
            if (scanning) binding.progressText.text = "Indexando arquivos… $count"
        }
    }

    private fun showProgress(message: String) {
        binding.progressText.text = message
        binding.progressOverlay.isVisible = true
        binding.fab.isVisible = false
        binding.emptyView.isVisible = false
    }

    private fun hideProgress() {
        binding.progressOverlay.isVisible = false
    }

    private fun clearSearch() {
        clearSearchState()
        render()
    }

    private fun clearSearchState() {
        searchQuery = ""
        suppressSearch = true
        searchView?.setQuery("", false)
        searchView?.isIconified = true
        suppressSearch = false
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Caminho", text))
        toast("Caminho copiado.")
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val PREFS = "amarelo_search"
        const val KEY_OPTIMIZE = "optimize_tree"
        const val KEY_GALLERY = "gallery_mode"
        const val KEY_LAST_REAL = "last_real_path"
        const val KEY_DO_NOT_ASK_DEFAULT_MANAGER = "do_not_ask_default_manager"
        const val STATE_DEFAULT_MANAGER_PROMPTED = "default_manager_prompted"
        const val ROLE_FILE_MANAGER = "android.app.role.FILE_MANAGER"
    }
}
