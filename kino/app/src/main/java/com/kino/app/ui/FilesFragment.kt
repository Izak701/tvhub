package com.kino.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.kino.app.R
import android.widget.EditText
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.data.Formats
import com.kino.app.data.Sites
import java.io.File

private const val SITE = "site:"
private const val ADD_SITE = "add-site"
private const val NO_DRIVE = "no-drive"

class FilesFragment : Fragment(R.layout.fragment_files), Refreshable {
    private var dir: File? = null // null — список хранилищ
    private var header: TextView? = null
    private var path: TextView? = null
    private var permBox: View? = null
    private var empty: TextView? = null
    private val adapter = FileAdapter({ open(it) }, { long(it) })
    private val back = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() = up() }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        uris.forEach { u -> runCatching { requireContext().contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        PlayerActivity.open(requireContext(), uris.map { it.toString() }, uris.map { displayName(it) }, 0)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        header = view.findViewById(R.id.header)
        path = view.findViewById(R.id.path)
        permBox = view.findViewById(R.id.permBox)
        empty = view.findViewById(R.id.empty)
        view.findViewById<RecyclerView>(R.id.list).apply { setupGrid(); adapter = this@FilesFragment.adapter }
        view.findViewById<ImageButton>(R.id.upBtn).setOnClickListener { up() }
        view.findViewById<ImageButton>(R.id.openFileBtn).setOnClickListener { runCatching { picker.launch(arrayOf("video/*", "audio/*", "application/*")) }.onFailure { android.widget.Toast.makeText(requireContext(), "На этом устройстве нет окна выбора файла", android.widget.Toast.LENGTH_LONG).show() } }
        view.findViewById<ImageButton>(R.id.openUrlBtn).setOnClickListener { openUrlDialog(requireContext()) }
        view.findViewById<MaterialButton>(R.id.permBtn).setOnClickListener { requestAccess() }
        view.findViewById<ImageButton>(R.id.savedBtn).setOnClickListener { show(kinoDir()) }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, back)
        if (!isTv(requireContext())) (view as LinearLayout).addView(filesTabs(requireContext(), "files"), 1)

        val last = prefs().getString("lastDir", null)?.let { File(it) }
        // подключена флешка — сначала список хранилищ, чтобы её было видно
        if (last != null && last.isDirectory && (drives().isEmpty() || drives().any { last.path.startsWith(it.first.path) })) dir = last
        refresh()
    }

    /** Флешку вставили или вынули — список обновляется сам. */
    private val mounts = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = dir
            if (d != null && !d.isDirectory) go(null) else refresh()
            if (i.action == Intent.ACTION_MEDIA_MOUNTED) { go(null); Toast.makeText(c, "Накопитель подключён", Toast.LENGTH_SHORT).show() }
        }
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(requireContext(), mounts, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED); addAction(Intent.ACTION_MEDIA_UNMOUNTED); addAction(Intent.ACTION_MEDIA_EJECT); addAction(Intent.ACTION_MEDIA_REMOVED); addDataScheme("file")
        }, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onStop() { runCatching { requireContext().unregisterReceiver(mounts) }; super.onStop() }

    override fun onHiddenChanged(hidden: Boolean) { super.onHiddenChanged(hidden); updateBack() }

    private fun prefs() = requireContext().getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) true
        else ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            val pkg = Uri.parse("package:" + requireContext().packageName)
            val ok = runCatching { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg)) }.isSuccess ||
                runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }.isSuccess
            // на части ТВ и проекторов такого экрана нет — обычного разрешения хватает, чтобы видеть видео
            if (!ok) if (Build.VERSION.SDK_INT <= 32) permLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                else Toast.makeText(requireContext(), "Настройка недоступна — выбирайте файлы кнопкой 📄", Toast.LENGTH_LONG).show()
        } else permLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /**
     * Флешки, USB-диски и карты памяти: папка и название. Список спрашиваем у системы:
     * саму папку /storage Android 11+ приложениям не показывает, и накопители раньше не находились.
     */
    private fun drives(): List<Pair<File, String>> {
        val c = context ?: return emptyList()
        val out = LinkedHashMap<String, String>()
        if (Build.VERSION.SDK_INT >= 24) runCatching {
            (c.getSystemService(Context.STORAGE_SERVICE) as android.os.storage.StorageManager).storageVolumes.forEach { v ->
                if (v.isPrimary || (v.state != Environment.MEDIA_MOUNTED && v.state != Environment.MEDIA_MOUNTED_READ_ONLY)) return@forEach
                val p = (if (Build.VERSION.SDK_INT >= 30) v.directory?.path else null)
                    ?: runCatching { v.javaClass.getMethod("getPath").invoke(v) as? String }.getOrNull() ?: v.uuid?.let { "/storage/$it" }
                if (p != null) out[p] = v.getDescription(c) ?: "Накопитель"
            }
        }
        // запасные пути: папки приложения на всех накопителях и прямой список (старые Android, приставки)
        runCatching { c.getExternalFilesDirs(null).filterNotNull().map { it.path.substringBefore("/Android/data") }.forEach { p -> out.getOrPut(p) { "Накопитель " + File(p).name } } }
        listOf("/storage", "/mnt/media_rw", "/mnt/usb").forEach { r -> File(r).listFiles()?.filter { it.isDirectory && it.canRead() }?.forEach { f -> out.getOrPut(f.path) { "Накопитель " + f.name } } }
        val main = Environment.getExternalStorageDirectory().path
        return out.filterKeys { it != main && !it.startsWith("/storage/emulated") && it != "/storage/self" }
            .map { File(it.key) to it.value }.distinctBy { it.first.name }
    }

    private fun roots(): List<File> = listOf(Environment.getExternalStorageDirectory()) + drives().map { it.first }

    private fun isRoot(f: File) = roots().any { it.absolutePath == f.absolutePath }

    override fun refresh() {
        if (view == null) return
        val access = hasAccess()
        permBox?.visibility = if (access) View.GONE else View.VISIBLE
        if (!access && dir != null) dir = null

        val d = dir
        val rows: List<FileAdapter.Row>
        if (d == null) {
            header?.text = "Файлы"; path?.text = "Хранилища и сайты"
            val storages = if (!access) emptyList() else {
                val main = Environment.getExternalStorageDirectory()
                val ext = drives().map { (f, n) -> FileAdapter.Row(f.absolutePath, n, "Флешка, USB-диск или карта памяти", true) }
                listOf(FileAdapter.Row(main.absolutePath, "Внутренняя память", main.absolutePath, true)) +
                    ext.ifEmpty { listOf(FileAdapter.Row(NO_DRIVE, "Внешний накопитель", "Подключите флешку или диск — появится здесь", true, icon = R.drawable.ic_layers)) }
            }
            val sites = Sites.all(requireContext()).map {
                FileAdapter.Row(SITE + it.url, it.name, (if (it.web) "Сайт · " else "Папки · ") + it.url, true,
                    icon = if (it.web) R.drawable.ic_globe else R.drawable.ic_link, site = it.url)
            }
            // готовые видео из приложения «VR Видео»
            val vr = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "VR Видео")
            val vrRow = if (access && vr.isDirectory) listOf(FileAdapter.Row(vr.absolutePath, "VR Видео", "Готовые 3D-видео из приложения «VR Видео»", true)) else emptyList()
            val saved = kinoDir()
            val savedRow = if (access) listOf(FileAdapter.Row(saved.absolutePath, "Скачанное в Kino", "Видео из вкладки «Загрузки» · ${saved.absolutePath}", true, icon = R.drawable.ic_download)) else emptyList()
            rows = savedRow + storages + vrRow + sites + FileAdapter.Row(ADD_SITE, "Добавить сайт", "Ссылка на страницу или папку с видео", true, icon = R.drawable.ic_add)
        } else {
            header?.text = d.name; path?.text = d.absolutePath
            val all = d.listFiles()?.filter { !it.isHidden } ?: emptyList()
            val dirs = all.filter { it.isDirectory }.sortedWith(compareBy(Formats.natural) { it.name })
            val files = all.filter { it.isFile && Formats.isMedia(it.name) }.sortedWith(compareBy(Formats.natural) { it.name })
            rows = dirs.map { FileAdapter.Row(it.absolutePath, it.name, "Папка", true) } +
                files.map {
                    FileAdapter.Row(it.absolutePath, it.name,
                        "${Formats.ext(it.name).uppercase()} · ${Formatter.formatShortFileSize(requireContext(), it.length())}", false, it.absolutePath)
                }
        }
        adapter.submit(rows)
        empty?.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        updateBack()
    }

    private fun updateBack() { back.isEnabled = !isHidden && dir != null }

    private fun open(r: FileAdapter.Row) {
        if (r.key == ADD_SITE) { siteDialog(null); return }
        if (r.key == NO_DRIVE) {
            refresh()
            if (drives().isEmpty()) MaterialAlertDialogBuilder(requireContext()).setTitle("Накопитель не найден")
                .setMessage("Вставьте флешку или USB-диск и подождите несколько секунд. Если не появился, проверьте формат: многие проекторы читают FAT32 и exFAT, но не NTFS.")
                .setPositiveButton("Понятно", null).show()
            return
        }
        if (r.key.startsWith(SITE)) {
            val site = Sites.all(requireContext()).firstOrNull { it.url == r.key.removePrefix(SITE) } ?: return
            openSite(site, site.web)
            return
        }
        if (r.isDir) { go(File(r.key)); return }
        val d = dir ?: return
        // все медиафайлы папки — плейлист (кроме самих плейлистов)
        val siblings = (d.listFiles() ?: emptyArray())
            .filter { it.isFile && (Formats.isVideo(it.name) || Formats.isAudio(it.name)) }
            .sortedWith(compareBy(Formats.natural) { it.name })
        val list = if (Formats.isPlaylist(r.name) || siblings.none { it.absolutePath == r.key }) listOf(File(r.key)) else siblings
        PlayerActivity.open(requireContext(), list.map { it.absolutePath }, list.map { it.name },
            list.indexOfFirst { it.absolutePath == r.key }.coerceAtLeast(0))
    }

    private fun long(r: FileAdapter.Row) {
        if (!r.key.startsWith(SITE)) return
        val site = Sites.all(requireContext()).firstOrNull { it.url == r.key.removePrefix(SITE) } ?: return
        MaterialAlertDialogBuilder(requireContext()).setTitle(site.name)
            .setItems(arrayOf(if (site.web) "Открыть как папки" else "Открыть как сайт", "Изменить", "Удалить")) { _, w ->
                when (w) {
                    0 -> openSite(site, !site.web)
                    1 -> siteDialog(site)
                    else -> { Sites.remove(requireContext(), site.url); refresh() }
                }
            }.show()
    }

    private fun openSite(site: Sites.Site, asWeb: Boolean) {
        val c = requireContext()
        if (asWeb) startActivity(Intent(c, WebPlayerActivity::class.java).putExtra("url", site.url))
        else startActivity(Intent(c, SiteActivity::class.java).putExtra("url", site.url).putExtra("name", site.name))
    }

    private fun siteDialog(old: Sites.Site?) {
        val ctx = requireContext()
        val pad = (20 * resources.displayMetrics.density).toInt()
        val name = EditText(ctx).apply { hint = "Название (необязательно)"; setSingleLine(); setText(old?.name) }
        val url = EditText(ctx).apply {
            hint = "https://мой-сайт.ru/videos/"; setSingleLine()
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            setText(old?.url)
        }
        val web = android.widget.CheckBox(ctx).apply {
            text = "Открывать как сайт (браузер без рекламы)"; isChecked = old?.web ?: true
        }
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0); addView(name); addView(url); addView(web) }
        MaterialAlertDialogBuilder(ctx).setTitle(if (old == null) "Добавить сайт" else "Изменить сайт").setView(box)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                var u = url.text.toString().trim()
                if (u.isEmpty()) return@setPositiveButton
                if (!u.contains("://")) u = "https://$u"
                val n = name.text.toString().trim().ifBlank { Uri.parse(u).host ?: u }
                Sites.put(ctx, Sites.Site(n, u, web.isChecked), old?.url)
                refresh()
            }.show()
    }

    private fun go(f: File?) {
        dir = f
        prefs().edit().putString("lastDir", f?.absolutePath).apply()
        refresh()
    }

    /** Открыть папку (кнопка «Скачанное», «Папка» в «Загрузках»). Папки ещё нет — создаём, чтобы было что показать. */
    fun show(f: File) {
        if (view == null) return
        if (!hasAccess()) { refresh(); Toast.makeText(requireContext(), "Сначала разрешите доступ к файлам", Toast.LENGTH_SHORT).show(); return }
        if (!f.isDirectory && !f.mkdirs()) { Toast.makeText(requireContext(), "Скачанных видео пока нет", Toast.LENGTH_SHORT).show(); return }
        go(f)
    }

    companion object {
        /** Куда Kino складывает скачанное. */
        fun kinoDir() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Kino")
    }

    private fun up() {
        val d = dir ?: return
        go(if (isRoot(d)) null else d.parentFile)
    }

    private fun displayName(u: Uri): String = runCatching {
        requireContext().contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: (u.lastPathSegment ?: u.toString())
}
