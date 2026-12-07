package com.example.peredacha

import android.app.Activity
import android.app.Dialog
import android.content.ContentResolver
import android.content.ContentUris
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.BaseAdapter
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors

/** Что можно отправить из собственного пространства: приложение (APK), фото, видео, музыка. */
class LibItem(
    val key: String,
    val title: String,
    val sub: String,
    val size: Long,
    val sendName: String,
    val uri: Uri?,
    val file: File?,
    val pkg: String?
) {
    fun open(cr: ContentResolver): InputStream =
        if (file != null) FileInputStream(file)
        else cr.openInputStream(uri!!) ?: throw IOException(L.f("Не удалось открыть {}", sendName))
}

/** Своё «пространство» приложения: вкладки Приложения / Фото / Видео / Музыка с выбором галочками. */
class Library(private val act: Activity, private val accent: Int) {

    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)
    private val thumbs = HashMap<String, Bitmap>()
    private val sel = LinkedHashMap<String, LibItem>()
    private var items: List<LibItem> = emptyList()
    private var all: List<LibItem> = emptyList()
    private lateinit var search: android.widget.EditText
    private var tab = 0
    private val tabNames = listOf(L.t("Приложения"), L.t("Фото"), L.t("Видео"), L.t("Музыка"), L.t("Из других приложений…"))

    private lateinit var dialog: Dialog
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var sendBtn: TextView
    private val tabViews = ArrayList<TextView>()
    private val adapter = Ad()

    private fun dp(v: Float) = (v * act.resources.displayMetrics.density + 0.5f).toInt()

    private fun rect(color: Int, r: Float, stroke: Int = 0): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dp(r).toFloat()
        if (stroke != 0) g.setStroke(dp(1f), stroke)
        return g
    }

    private fun fmt(b: Long): String = when {
        b >= 1L shl 30 -> String.format(L.t("%.1f ГБ"), b / 1073741824.0)
        b >= 1L shl 20 -> String.format(L.t("%.1f МБ"), b / 1048576.0)
        b >= 1L shl 10 -> String.format(L.t("%d КБ"), b shr 10)
        else -> L.f("{} Б", b)
    }

    fun show(onSend: (List<LibItem>) -> Unit, onOther: () -> Unit) {
        dialog = Dialog(act, android.R.style.Theme_Material_NoActionBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(act)
        root.orientation = LinearLayout.VERTICAL
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#17123A"), Color.parseColor("#0D1B2A"), Color.parseColor("#08080F"))
        )
        root.setPadding(dp(16f), dp(14f), dp(16f), dp(12f))

        val title = TextView(act)
        title.text = L.t("Мои файлы")
        title.setTextColor(Color.WHITE)
        title.setTypeface(null, Typeface.BOLD)
        title.textSize = 22f
        title.setPadding(dp(4f), 0, 0, dp(10f))
        root.addView(title)

        val hs = HorizontalScrollView(act)
        hs.isHorizontalScrollBarEnabled = false
        val tabsRow = LinearLayout(act)
        tabsRow.orientation = LinearLayout.HORIZONTAL
        for ((i, n) in tabNames.withIndex()) {
            val t = TextView(act)
            t.text = n
            t.gravity = Gravity.CENTER
            t.textSize = 15f
            t.setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            t.isFocusable = true
            t.isClickable = true
            t.setOnClickListener {
                if (i == tabNames.size - 1) {
                    dialog.dismiss()
                    onOther()
                } else {
                    setTab(i)
                }
            }
            val lp = LinearLayout.LayoutParams(-2, -2)
            lp.marginEnd = dp(8f)
            tabsRow.addView(t, lp)
            tabViews.add(t)
        }
        hs.addView(tabsRow)
        root.addView(hs, LinearLayout.LayoutParams(-1, -2))

        // Поиск: строка всегда на виду, но сама не открывается — нажмите на неё или кнопку «вверх» от списка
        search = android.widget.EditText(act)
        search.hint = L.t("🔍  Поиск по названию")
        search.setHintTextColor(Color.parseColor("#80FFFFFF"))
        search.setTextColor(Color.WHITE)
        search.textSize = 16f
        search.setSingleLine()
        search.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        search.setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
        search.background = rect(Color.parseColor("#26FFFFFF"), 20f)
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                applyQuery()
            }
        })
        search.setOnEditorActionListener { _, _, _ ->
            list.requestFocus()
            true
        }
        val slp = LinearLayout.LayoutParams(-1, -2)
        slp.topMargin = dp(10f)
        root.addView(search, slp)

        list = ListView(act)
        list.divider = null
        list.selector = rect(Color.parseColor("#33FFFFFF"), 14f, accent)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val it = items.getOrNull(pos) ?: return@setOnItemClickListener
            if (sel.containsKey(it.key)) sel.remove(it.key) else sel[it.key] = it
            adapter.notifyDataSetChanged()
            updateSend()
        }
        val fl = android.widget.FrameLayout(act)
        fl.addView(list, android.widget.FrameLayout.LayoutParams(-1, -1))
        empty = TextView(act)
        empty.setTextColor(Color.parseColor("#B3FFFFFF"))
        empty.gravity = Gravity.CENTER
        empty.textSize = 16f
        fl.addView(empty, android.widget.FrameLayout.LayoutParams(-1, -1))
        val flp = LinearLayout.LayoutParams(-1, 0, 1f)
        flp.topMargin = dp(10f)
        root.addView(fl, flp)

        val bottom = LinearLayout(act)
        bottom.orientation = LinearLayout.HORIZONTAL
        val cancel = TextView(act)
        cancel.text = L.t("Отмена")
        styleBtn(cancel, false)
        cancel.setOnClickListener { dialog.dismiss() }
        sendBtn = TextView(act)
        styleBtn(sendBtn, true)
        sendBtn.setOnClickListener {
            if (sel.isNotEmpty()) {
                val out = ArrayList(sel.values)
                dialog.dismiss()
                onSend(out)
            }
        }
        val b1 = LinearLayout.LayoutParams(0, dp(52f), 1f)
        b1.marginEnd = dp(10f)
        bottom.addView(cancel, b1)
        bottom.addView(sendBtn, LinearLayout.LayoutParams(0, dp(52f), 2f))
        val blp = LinearLayout.LayoutParams(-1, -2)
        blp.topMargin = dp(10f)
        root.addView(bottom, blp)

        dialog.setContentView(root)
        dialog.window?.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        dialog.setOnDismissListener { pool.shutdownNow() }
        dialog.show()
        setTab(0)
        updateSend()
    }

    private fun styleBtn(t: TextView, main: Boolean) {
        t.gravity = Gravity.CENTER
        t.textSize = 17f
        t.setTypeface(null, Typeface.BOLD)
        t.isFocusable = true
        t.isClickable = true
        t.setTextColor(if (main) Color.BLACK else Color.WHITE)
        t.background = rect(if (main) accent else Color.parseColor("#33FFFFFF"), 26f)
    }

    private fun updateSend() {
        val n = sel.size
        sendBtn.text = if (n == 0) L.t("Выберите файлы") else L.f("Отправить ({})", n)
        sendBtn.alpha = if (n == 0) 0.5f else 1f
    }

    private fun applyQuery() {
        val q = search.text.toString().trim().lowercase()
        items = if (q.isEmpty()) all else all.filter { it.title.lowercase().contains(q) }
        adapter.notifyDataSetChanged()
        empty.text = if (all.isEmpty()) L.t("Здесь пока ничего нет") else L.t("Ничего не найдено")
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun setTab(i: Int) {
        tab = i
        search.setText("")
        for ((k, t) in tabViews.withIndex()) {
            val on = k == i
            t.setTextColor(if (on) Color.BLACK else Color.WHITE)
            t.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
            t.background = rect(if (on) accent else Color.parseColor("#26FFFFFF"), 22f)
        }
        load()
    }

    private fun mediaPerm(kind: Int): String =
        if (Build.VERSION.SDK_INT >= 33) {
            when (kind) {
                1 -> "android.permission.READ_MEDIA_IMAGES"
                2 -> "android.permission.READ_MEDIA_VIDEO"
                else -> "android.permission.READ_MEDIA_AUDIO"
            }
        } else {
            "android.permission.READ_EXTERNAL_STORAGE"
        }

    private fun load() {
        all = emptyList()
        items = emptyList()
        adapter.notifyDataSetChanged()
        empty.text = L.t("Загрузка…")
        empty.visibility = View.VISIBLE
        val my = tab
        if (my in 1..3) {
            val p = mediaPerm(my)
            if (act.checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                act.requestPermissions(arrayOf(p), 77)
                empty.text = L.t("Разрешите доступ к файлам\nи откройте эту вкладку снова")
                return
            }
        }
        pool.execute {
            val res = try {
                if (my == 0) loadApps() else loadMedia(my)
            } catch (e: Throwable) {
                emptyList()
            }
            ui.post {
                if (tab != my) return@post
                all = res
                applyQuery()
            }
        }
    }

    private fun loadApps(): List<LibItem> {
        val pm = act.packageManager
        val out = ArrayList<LibItem>()
        for (ai in pm.getInstalledApplications(0)) {
            if ((ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0) continue
            if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue
            val f = File(ai.sourceDir)
            if (!f.exists()) continue
            val label = ai.loadLabel(pm).toString()
            out.add(LibItem("app:" + ai.packageName, label, fmt(f.length()) + "  ·  APK", f.length(), "${label}.apk", null, f, ai.packageName))
        }
        out.sortBy { it.title.lowercase() }
        return out
    }

    private fun loadMedia(kind: Int): List<LibItem> {
        val base = when (kind) {
            1 -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            2 -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val out = ArrayList<LibItem>()
        val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE)
        act.contentResolver.query(base, proj, null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { c ->
            while (c.moveToNext() && out.size < 600) {
                val id = c.getLong(0)
                val name = c.getString(1) ?: "file${id}"
                val size = c.getLong(2)
                out.add(LibItem("m${kind}:${id}", name, fmt(size), size, name, ContentUris.withAppendedId(base, id), null, null))
            }
        }
        return out
    }

    private inner class Ad : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row: LinearLayout
            val iv: ImageView
            val t1: TextView
            val t2: TextView
            val ck: TextView
            if (convertView == null) {
                row = LinearLayout(act)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(dp(10f), dp(8f), dp(14f), dp(8f))
                iv = ImageView(act)
                iv.scaleType = ImageView.ScaleType.CENTER_CROP
                val ilp = LinearLayout.LayoutParams(dp(52f), dp(52f))
                ilp.marginEnd = dp(14f)
                row.addView(iv, ilp)
                val col = LinearLayout(act)
                col.orientation = LinearLayout.VERTICAL
                t1 = TextView(act)
                t1.setTextColor(Color.WHITE)
                t1.textSize = 17f
                t1.setSingleLine()
                t1.ellipsize = android.text.TextUtils.TruncateAt.END
                t2 = TextView(act)
                t2.setTextColor(Color.parseColor("#99FFFFFF"))
                t2.textSize = 13f
                t2.setSingleLine()
                col.addView(t1)
                col.addView(t2)
                row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                ck = TextView(act)
                ck.textSize = 22f
                ck.setTypeface(null, Typeface.BOLD)
                row.addView(ck, LinearLayout.LayoutParams(-2, -2))
                row.tag = arrayOf<View>(iv, t1, t2, ck)
            } else {
                row = convertView as LinearLayout
                @Suppress("UNCHECKED_CAST")
                val a = row.tag as Array<View>
                iv = a[0] as ImageView
                t1 = a[1] as TextView
                t2 = a[2] as TextView
                ck = a[3] as TextView
            }
            val it = items[position]
            t1.text = it.title
            t2.text = it.sub
            val on = sel.containsKey(it.key)
            ck.text = if (on) "✓" else ""
            ck.setTextColor(accent)
            row.background = rect(if (on) (accent and 0x00FFFFFF) or 0x33000000 else Color.parseColor("#14FFFFFF"), 14f)
            iv.tag = it.key
            iv.setImageDrawable(null)
            val cached = thumbs[it.key]
            if (cached != null) {
                iv.setImageBitmap(cached)
            } else if (!pool.isShutdown) {
                val k = it.key
                try {
                    pool.execute {
                        var bmp: Bitmap? = null
                        var dr: android.graphics.drawable.Drawable? = null
                        try {
                            if (it.pkg != null) {
                                dr = act.packageManager.getApplicationIcon(it.pkg)
                            } else if (Build.VERSION.SDK_INT >= 29 && it.uri != null && !k.startsWith("m3")) {
                                bmp = act.contentResolver.loadThumbnail(it.uri, Size(120, 120), null)
                            }
                        } catch (e: Throwable) {
                        }
                        if (bmp != null) thumbs[k] = bmp
                        ui.post {
                            if (iv.tag == k) {
                                if (bmp != null) iv.setImageBitmap(bmp) else if (dr != null) iv.setImageDrawable(dr)
                            }
                        }
                    }
                } catch (e: Throwable) {
                }
            }
            return row
        }
    }
}
