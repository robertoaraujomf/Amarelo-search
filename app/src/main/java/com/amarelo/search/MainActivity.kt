package com.amarelo.search

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.recyclerview.widget.LinearLayoutManager
import com.amarelo.search.databinding.ActivityMainBinding
import com.amarelo.search.databinding.DialogInputBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: VirtualStore
    private lateinit var repo: FileRepository
    private lateinit var adapter: FileListAdapter
    private lateinit var prefs: android.content.SharedPreferences

    private var optimize = false
    private var currentRealDir: File? = null
    private var currentVirtualPath = ""
    private var index: FileIndex? = null
    private var virtualTree: VirtualTree? = null
    private var storageRoots: List<StorageRoot> = emptyList()

    private var baseItems: List<UiItem> = emptyList()
    private var currentItems: List<UiItem> = emptyList()
    private var searchQuery = ""
    private var suppressSearch = false

    private var selectionMode = false
    private val selectedKeys = LinkedHashSet<String>()
    private var actionMode: ActionMode? = null

    private var scanning = false
    private var scanGeneration = 0
    private var afterScan: (() -> Unit)? = null
    private var lastProgressUpdate = 0L

    private var nonPhotoScanning = false
    private var nonPhotoGeneration = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    private var permissionGranted = false
    private var searchView: SearchView? = null
    private var suppressCheckbox = false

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
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        binding.toolbar.setNavigationOnClickListener { goUp() }

        store = VirtualStore(this)
        repo = FileRepository(this)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        optimize = prefs.getBoolean(KEY_OPTIMIZE, false)
        storageRoots = runCatching { repo.storageRoots() }.getOrDefault(emptyList())

        val savedReal = prefs.getString(KEY_LAST_REAL, null)?.let(::File)
        currentRealDir = savedReal?.takeIf { it.exists() && it.isDirectory }
            ?: storageRoots.firstOrNull()?.dir
            ?: Environment.getExternalStorageDirectory()

        setupRecycler()
        setupCheckbox()
        binding.grantButton.setOnClickListener { requestStorageAccess() }
        binding.fab.setOnClickListener { showNewFolderDialog() }
        binding.selectNonPhotos.setOnClickListener { selectNonPhotos() }
        binding.deleteWebp.setOnClickListener { confirmDeleteWebp() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    selectionMode -> finishSelection()
                    searchQuery.isNotEmpty() -> clearSearch()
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
    }

    override fun onPause() {
        super.onPause()
        currentRealDir?.let { prefs.edit().putString(KEY_LAST_REAL, it.absolutePath).apply() }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        val searchItem = menu.findItem(R.id.action_search)
        searchView = searchItem?.actionView as? SearchView
        searchView?.queryHint = "Buscar nesta pasta"
        searchView?.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = true

            override fun onQueryTextChange(query: String?): Boolean {
                if (suppressSearch) return true
                if (selectionMode) finishSelection()
                searchQuery = query.orEmpty()
                applyFilterAndSubmit()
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
        adapter = FileListAdapter(
            onClick = { item ->
                if (selectionMode) toggleSelection(item) else openItem(item)
            },
            onLongClick = { item ->
                if (selectionMode) toggleSelection(item) else startSelection(item)
            }
        )
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter
    }

    private fun setupCheckbox() {
        suppressCheckbox = true
        binding.checkOptimize.isChecked = optimize
        suppressCheckbox = false
        binding.checkOptimize.setOnCheckedChangeListener { _, checked ->
            if (suppressCheckbox || checked == optimize) return@setOnCheckedChangeListener
            optimize = checked
            prefs.edit().putBoolean(KEY_OPTIMIZE, optimize).apply()
            finishSelection()
            clearSearchState()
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
                binding.recycler.isVisible = false
                binding.emptyView.isVisible = false
                binding.fab.isVisible = false
                binding.imageTools.isVisible = false
                binding.footer.text = ""
                setBreadcrumb(listOf(Crumb("Árvore otimizada", null)))
                binding.toolbar.navigationIcon = null
                if (!scanning) ensureIndex(force = false) { render() }
                return
            }

            val tree = VirtualTree.build(activeIndex, store)
            virtualTree = tree
            var path = currentVirtualPath
            if (path.isNotEmpty() && tree.folder(path) == null) {
                path = tree.nearestExistingParent(path)
                currentVirtualPath = path
            }
            baseItems = tree.itemsAt(path)
            binding.recycler.isVisible = true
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
            binding.imageTools.isVisible = path == FileCategory.IMAGES.folderName
            updateNavigationIcon(canGoUp())
        } else {
            virtualTree = null
            var dir = currentRealDir
            val roots = if (index != null) index!!.roots else storageRoots
            if (dir == null || !dir.exists() || !dir.isDirectory) {
                dir = roots.firstOrNull()?.dir ?: Environment.getExternalStorageDirectory()
            }
            currentRealDir = dir
            val children = repo.listRealDirectory(dir)
            baseItems = children.map { toRealItem(it) }
            binding.recycler.isVisible = true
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

    private fun renderNoPermission() {
        binding.permissionCard.isVisible = true
        binding.recycler.isVisible = false
        binding.emptyView.isVisible = false
        binding.fab.isVisible = false
        binding.imageTools.isVisible = false
        binding.footer.isVisible = false
        binding.progressOverlay.isVisible = false
        binding.breadcrumb.removeAllViews()
        binding.toolbar.navigationIcon = null
        adapter.submitList(emptyList())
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
        val query = searchQuery.trim().lowercase(Locale.getDefault())
        val filtered = if (query.isEmpty()) {
            baseItems
        } else {
            baseItems.filter { item ->
                item.name.lowercase(Locale.getDefault()).contains(query) ||
                    item.subtitle.lowercase(Locale.getDefault()).contains(query)
            }
        }
        currentItems = filtered
        adapter.submitList(filtered)
        adapter.updateSelection(selectionMode, selectedKeys)
        val empty = filtered.isEmpty() && !scanning
        binding.emptyView.isVisible = empty
        binding.recycler.isVisible = !empty && permissionGranted
        if (empty) {
            if (query.isNotEmpty()) {
                binding.emptyTitle.setText(R.string.no_results)
                binding.emptyHint.setText(R.string.no_results_hint)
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
        if (optimize) return currentVirtualPath.isNotEmpty()
        val dir = currentRealDir ?: return false
        val root = findRootFor(dir) ?: return dir.parentFile != null
        return dir.absolutePath != root.dir.absolutePath
    }

    private fun goUp() {
        if (!permissionGranted) return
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

    private fun navigateVirtual(path: String) {
        finishSelection()
        clearSearchState()
        currentVirtualPath = path
        render()
    }

    private fun navigateReal(dir: File) {
        finishSelection()
        clearSearchState()
        currentRealDir = dir
        prefs.edit().putString(KEY_LAST_REAL, dir.absolutePath).apply()
        render()
    }

    private fun openItem(item: UiItem) {
        when (item.kind) {
            ItemKind.REAL_FOLDER -> item.realPath?.let { navigateReal(File(it)) }
            ItemKind.VIRTUAL_FOLDER -> item.virtualPath?.let { navigateVirtual(it) }
            ItemKind.REAL_FILE, ItemKind.VIRTUAL_FILE -> item.realPath?.let { openFile(File(it)) }
        }
    }

    private fun openFile(file: File) {
        if (!file.exists() || !file.isFile) {
            toast("Arquivo indisponível.")
            return
        }
        val mime = FileTypes.mimeOf(file.name)
        try {
            val uri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri(file.name, uri)
            }
            startActivity(Intent.createChooser(intent, "Abrir com"))
        } catch (_: Throwable) {
            toast("Nenhum aplicativo encontrado para abrir este arquivo.")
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
        actionMode = startSupportActionMode(selectionCallback)
        adapter.updateSelection(true, selectedKeys)
        actionMode?.title = getString(R.string.selection_title, selectedKeys.size)
    }

    private fun toggleSelection(item: UiItem) {
        if (!item.canBeSelected) return
        if (!selectedKeys.remove(item.key)) selectedKeys.add(item.key)
        if (selectedKeys.isEmpty()) {
            finishSelection()
        } else {
            adapter.updateSelection(selectionMode, selectedKeys)
            actionMode?.title = getString(R.string.selection_title, selectedKeys.size)
            actionMode?.invalidate()
        }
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

    private fun showAbout() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Amarelo Search 1.3.0")
            .setMessage(
                "Gerenciador de arquivos com uma árvore otimizada.\n\n" +
                    "• Marque “Otimizar árvore de arquivos” para ver apenas Imagens, Vídeos, Documentos, Áudios e Outros conteúdos.\n" +
                    "• Imagens e vídeos aparecem com miniatura.\n" +
                    "• Na pasta Imagens, o botão “Selecionar imagens que não são fotos” detecta capturas, memes, documentos, gráficos e outras imagens que não são fotos.\n" +
                    "• Ainda na pasta Imagens, o botão “Excluir arquivos webp” apaga definitivamente todos os arquivos .webp, após confirmação.\n" +
                    "• Os áudios de apps de conversa ficam em Áudios › Conversas.\n" +
                    "• A árvore otimizada mostra apenas conteúdo do usuário: arquivos de sistema e dados privados de apps (bancos, configurações, caches, backups e chaves) são ocultados.\n" +
                    "• A árvore otimizada guarda somente referências: nenhum arquivo é copiado ou duplicado.\n" +
                    "• Mover dentro da árvore otimizada não altera o local original.\n" +
                    "• Renomear e excluir afetam o arquivo real nas duas árvores.\n\n" +
                    "O app não envia seus arquivos para a internet."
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

    /**
     * Runs the on-device non-photo detector over the images shown in "Imagens" and
     * starts a selection with every match, so the user can review before acting.
     */
    private fun selectNonPhotos() {
        if (!permissionGranted) return
        if (!optimize || currentVirtualPath != FileCategory.IMAGES.folderName) return

        val candidates = currentItems.filter {
            it.kind == ItemKind.VIRTUAL_FILE && FileTypes.isImage(it.name)
        }
        if (candidates.isEmpty()) {
            toast("Nenhuma imagem nesta pasta para analisar.")
            return
        }

        val generation = ++nonPhotoGeneration
        nonPhotoScanning = true
        binding.selectNonPhotos.isEnabled = false
        showProgress("Analisando imagens… 0/${candidates.size}")

        Thread {
            val matches = ArrayList<UiItem>()
            candidates.forEachIndexed { index, item ->
                val file = item.file
                if (file != null && ImageClassifier.isNonPhoto(file)) {
                    matches.add(item)
                }
                publishNonPhotoProgress(generation, index + 1, candidates.size)
            }
            runOnUiThread {
                if (generation != nonPhotoGeneration) return@runOnUiThread
                nonPhotoScanning = false
                hideProgress()
                binding.selectNonPhotos.isEnabled = true
                if (!optimize || currentVirtualPath != FileCategory.IMAGES.folderName) {
                    render()
                    return@runOnUiThread
                }
                if (matches.isEmpty()) {
                    render()
                    toast("Nenhuma imagem que não seja foto foi encontrada.")
                } else {
                    selectItems(matches)
                }
            }
        }.start()
    }

    private fun publishNonPhotoProgress(generation: Int, done: Int, total: Int) {
        val now = SystemClock.elapsedRealtime()
        if (done != total && now - lastProgressUpdate < 160) return
        lastProgressUpdate = now
        mainHandler.post {
            if (nonPhotoScanning && generation == nonPhotoGeneration) {
                binding.progressText.text = "Analisando imagens… $done/$total"
            }
        }
    }

    private fun selectItems(items: List<UiItem>) {
        if (items.isEmpty()) return
        finishSelection()
        selectionMode = true
        selectedKeys.clear()
        items.forEach { selectedKeys.add(it.key) }
        actionMode = startSupportActionMode(selectionCallback)
        adapter.updateSelection(true, selectedKeys)
        actionMode?.title = getString(R.string.selection_title, selectedKeys.size)
        toast(
            "${items.size} ${FileTypes.plural(items.size, "imagem selecionada", "imagens selecionadas")}."
        )
    }

    /**
     * Deletes every .webp image found in the index. The button only exists inside
     * "Imagens", and the action is irreversible, so the user must confirm first.
     */
    private fun confirmDeleteWebp() {
        if (!permissionGranted) return
        if (!optimize || currentVirtualPath != FileCategory.IMAGES.folderName) return

        val activeIndex = index
        if (activeIndex == null) {
            toast("Aguarde a indexação dos arquivos.")
            return
        }
        val candidates = activeIndex.files.filter {
            FileTypes.extensionOf(it.name) == "webp"
        }
        if (candidates.isEmpty()) {
            toast("Nenhum arquivo webp foi encontrado.")
            return
        }
        val totalSize = candidates.sumOf { it.size }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(
                "Excluir ${candidates.size} " +
                    FileTypes.plural(candidates.size, "arquivo webp", "arquivos webp") + "?"
            )
            .setMessage(
                "Todos os arquivos .webp (${FileTypes.formatSize(totalSize)}) serão excluídos " +
                    "definitivamente do armazenamento original e das duas árvores. " +
                    "Esta ação não pode ser desfeita."
            )
            .setPositiveButton(R.string.delete) { _, _ -> performDeleteWebp(candidates) }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                ?.setTextColor(ContextCompat.getColor(this, R.color.danger))
        }
        dialog.show()
    }

    private fun performDeleteWebp(candidates: List<IndexedFile>) {
        finishSelection()
        val total = candidates.size
        showProgress("Excluindo arquivos webp… 0/$total")
        Thread {
            var deleted = 0
            var failures = 0
            var removedBytes = 0L
            val removedPaths = ArrayList<String>(total)
            candidates.forEachIndexed { position, file ->
                val target = File(file.path)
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
                        binding.progressText.text = "Excluindo arquivos webp… $done/$total"
                    }
                }
            }
            runOnUiThread {
                removedPaths.forEach { path ->
                    store.removeMovesUnder(path)
                    index = index?.let { repo.withDeleted(it, path) }
                }
                hideProgress()
                render()
                val summary = buildString {
                    append(deleted).append(' ')
                    append(
                        FileTypes.plural(
                            deleted,
                            "arquivo webp excluído",
                            "arquivos webp excluídos"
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
        const val KEY_LAST_REAL = "last_real_path"
    }
}
