package com.kino.app.ui

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.CloudStore
import com.kino.app.player.Downloads
import com.kino.app.player.Downloads.Item
import com.kino.app.player.Downloads.St

/** Вкладка «Загрузки»: что качается (проценты, время, скорость), очередь, прерванное и готовое. */
class DownloadsFragment : Fragment(), Refreshable {
    private val ui = Handler(Looper.getMainLooper())
    private val rows = ArrayList<Item>()
    private var list: RecyclerView? = null
    private var sub: TextView? = null
    private var empty: TextView? = null
    private var many: TextView? = null
    private var all: TextView? = null
    private var toAll: TextView? = null
    private var where: TextView? = null
    private val cloud by lazy { CloudStore.installed(requireContext()) }
    /** Скачанное, которое можно перенести на домашний сервер. */
    private fun movable(i: Item) = i.state == St.DONE && !i.away && (i.cloud == Downloads.Cl.NO || i.cloud == Downloads.Cl.ERROR)
    private fun toCloud(i: Item) = CloudStore.move(requireActivity(), i.name) { Downloads.toCloud(listOf(i), it); refresh() }
    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun col(id: Int) = ContextCompat.getColor(requireContext(), id)

    // ---------- выбор нескольких ----------
    private val picked = LinkedHashSet<String>()
    private var picking = false
    private var tools: LinearLayout? = null
    private var count: TextView? = null
    private var sendBtn: TextView? = null
    private var usual: View? = null
    private val back = object : androidx.activity.OnBackPressedCallback(false) { override fun handleOnBackPressed() = pickEnd() }
    private fun chosen() = Downloads.items.filter { it.id in picked }
    private fun pick(i: Item) { picking = true; if (!picked.remove(i.id)) picked += i.id; if (picked.isEmpty()) picking = false; redraw() }
    private fun pickEnd() { picking = false; picked.clear(); redraw() }
    private fun redraw() { refresh(); ad.notifyItemRangeChanged(0, rows.size, 0) }

    private fun tools(c: Context) = LinearLayout(c).apply {
        setPadding(px(16), px(4), px(12), px(8)); gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
        fun add(t: String, click: (List<Item>) -> Unit) = chip(c, t) { click(chosen()) }.also { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) }) }
        add("✕") { pickEnd() }
        count = TextView(c).apply { textSize = 15f; setTextColor(col(R.color.text)); typeface = android.graphics.Typeface.DEFAULT_BOLD }.also { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10) }) }
        if (cloud) sendBtn = add("🏠 На сервер") { l ->
            val m = l.filter(::movable)
            if (m.isEmpty()) Toast.makeText(c, "Отправить можно только готовые файлы", Toast.LENGTH_SHORT).show()
            else CloudStore.move(requireActivity(), "На домашний сервер: ${m.size}") { Downloads.toCloud(m, it); pickEnd() }
        }
        add("Удалить") { l ->
            MaterialAlertDialogBuilder(c).setTitle("Удалить выбранное: ${l.size}?").setMessage("Файлы и скачанные части будут удалены с устройства. То, что уже на сервере, там останется.")
                .setNegativeButton("Нет", null).setPositiveButton("Удалить") { _, _ -> l.forEach { Downloads.remove(it, !it.away) }; pickEnd() }.show()
        }
        add("Убрать из списка") { l ->
            val d = l.filter { it.state == St.DONE }
            d.forEach { Downloads.remove(it, false) }
            if (d.size < l.size) Toast.makeText(c, "Недокачанные остались: их можно только удалить", Toast.LENGTH_SHORT).show()
            pickEnd()
        }
        add("Пауза") { l -> l.forEach { if (it.state == St.RUNNING || it.state == St.QUEUED || it.state == St.PREP) Downloads.pause(it) }; pickEnd() }
        add("Продолжить") { l -> l.reversed().forEach { if (it.state == St.PAUSED || it.state == St.ERROR) Downloads.resume(it) }; pickEnd() }
        add("Выбрать все") { picked.clear(); picked += rows.map { it.id }; redraw() }
    }

    private val tick = object : Runnable { override fun run() { refresh(); ui.postDelayed(this, 1500) } }

    override fun onCreateView(inf: LayoutInflater, parent: ViewGroup?, saved: Bundle?): View {
        val c = requireContext()
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), px(10), px(12), px(4)) }
        head.addView(TextView(c).apply { text = "Загрузки"; textSize = 24f; setTextColor(col(R.color.text)); typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.NORMAL) })
        sub = TextView(c).apply { textSize = 12f; setTextColor(col(R.color.text2)) }.also { head.addView(it) }
        root.addView(head)
        if (!isTv(c)) root.addView(filesTabs(c, "downloads"))
        val bar = LinearLayout(c).apply { setPadding(px(16), px(4), px(12), px(8)) }
        all = chip(c, "") { if (Downloads.active() > 0) Downloads.pauseAll() else Downloads.resumeAll(); refresh() }.also { bar.addView(it) }
        many = chip(c, "") {
            MaterialAlertDialogBuilder(c).setTitle("Сколько видео качать сразу")
                .setSingleChoiceItems(arrayOf("По одному, друг за другом", "Два сразу", "Три сразу"), Downloads.parallel - 1) { d, w -> Downloads.parallel = w + 1; d.dismiss(); refresh() }.show()
        }.also { bar.addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) }) }
        chip(c, "📁 Папка") { (activity as? MainActivity)?.openFolder(FilesFragment.kinoDir()) }.also { bar.addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) }) }
        // ряд кнопок шире экрана телефона — листается
        root.addView(android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(bar) }.also { usual = it })
        root.addView(android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(tools(c).also { tools = it }) })
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, back)
        chip(c, "Выбрать") { picking = true; Toast.makeText(c, "Нажимайте на видео, чтобы отметить", Toast.LENGTH_SHORT).show() }.also { bar.addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) }) }
        if (CloudStore.installed(c)) {
            val m = LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) }
            toAll = chip(c, "🏠 Всё скачанное на сервер") {
                val l = Downloads.items.filter { movable(it) }
                CloudStore.move(requireActivity(), "На домашний сервер: ${l.size}") { Downloads.toCloud(l, it); refresh() }
            }.also { bar.addView(it, m) }
            where = chip(c, CloudStore.about(c)) { CloudStore.settings(requireActivity()) { where?.text = CloudStore.about(c) } }.also { bar.addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) }) }
        }
        val box = android.widget.FrameLayout(c)
        list = RecyclerView(c).apply { layoutManager = LinearLayoutManager(c); adapter = ad; itemAnimator = null; clipToPadding = false; setPadding(px(8), 0, px(8), px(16)) }
            .also { box.addView(it, -1, -1) }
        empty = TextView(c).apply { text = "Здесь появятся скачанные видео.\nЧтобы скачать: меню плеера ⋮ → «Скачать»."; gravity = Gravity.CENTER; setTextColor(col(R.color.text2)); setPadding(px(32), px(32), px(32), px(32)) }
            .also { box.addView(it, android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) }
        root.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        refresh()
        return root
    }

    override fun onDestroyView() { list = null; sub = null; empty = null; many = null; all = null; toAll = null; where = null; tools = null; count = null; sendBtn = null; usual = null; picking = false; picked.clear(); super.onDestroyView() }
    override fun onResume() { super.onResume(); if (!isHidden) start() }
    override fun onPause() { ui.removeCallbacks(tick); super.onPause() }
    override fun onHiddenChanged(hidden: Boolean) { super.onHiddenChanged(hidden); if (hidden) { ui.removeCallbacks(tick); pickEnd() } else if (isResumed) start() }
    private fun start() { ui.removeCallbacks(tick); ui.post(tick) }

    private fun chip(c: Context, t: String, click: () -> Unit) = TextView(c).apply {
        text = t; textSize = 14f; setTextColor(android.graphics.Color.WHITE); setPadding(px(14), px(8), px(14), px(8))
        setBackgroundResource(R.drawable.bg_chip_btn); isFocusable = true; isClickable = true; setOnClickListener { click() }
    }

    override fun refresh() {
        val l = list ?: return
        // сначала то, что качается, затем очередь по порядку, прерванное и готовое
        val now = Downloads.items.sortedWith(compareBy<Item> { when (it.state) { St.RUNNING -> 0; St.PREP, St.QUEUED -> 1; St.PAUSED, St.ERROR -> 2; St.DONE -> 3 } }
            .thenBy { if (it.state == St.DONE) -it.time else it.time })
        val run = now.count { it.state == St.RUNNING }; val wait = now.count { it.state == St.QUEUED || it.state == St.PREP }; val halt = now.count { it.state == St.PAUSED || it.state == St.ERROR }
        val speed = now.sumOf { it.speed }.toLong()
        sub?.text = listOf(if (run > 0) "качается $run" else "", if (wait > 0) "в очереди $wait" else "", if (halt > 0) "прервано $halt" else "",
            "готово ${now.size - run - wait - halt}", if (run > 0) "${Downloads.mb(speed)}/с" else "").filter { it.isNotEmpty() }.joinToString(" · ")
        many?.text = Downloads.parallel.let { if (it == 1) "По очереди" else "Сразу $it" }
        all?.text = if (run + wait > 0) "Пауза всем" else "Продолжить все"
        all?.visibility = if (run + wait + halt > 0) View.VISIBLE else View.GONE
        toAll?.visibility = if (now.any(::movable)) View.VISIBLE else View.GONE
        picked.retainAll(now.map { it.id }.toSet())
        tools?.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        usual?.visibility = if (picked.isEmpty()) View.VISIBLE else View.GONE
        count?.text = "Выбрано: ${picked.size}"
        sendBtn?.visibility = if (now.any { it.id in picked && movable(it) }) View.VISIBLE else View.GONE
        back.isEnabled = picked.isNotEmpty() && !isHidden
        empty?.visibility = if (now.isEmpty()) View.VISIBLE else View.GONE
        if (now == rows) {
            // те же строки: обновляем цифры на месте, чтобы фокус пульта не прыгал
            for (i in 0 until l.childCount) (l.getChildViewHolder(l.getChildAt(i)) as? VH)?.let { h -> h.item?.let { h.bind(it) } }
        } else {
            val focus = l.findFocus()?.let { f -> (l.findContainingViewHolder(f) as? VH)?.item }
            rows.clear(); rows += now; ad.notifyDataSetChanged()
            if (focus != null) l.post { rows.indexOf(focus).takeIf { it >= 0 }?.let { i -> l.findViewHolderForAdapterPosition(i)?.itemView?.requestFocus() } }
        }
    }

    private val ad = object : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(p.context)
        override fun onBindViewHolder(h: VH, i: Int) = h.bind(rows[i])
    }

    private inner class VH(c: Context, val box: LinearLayout = LinearLayout(c)) : RecyclerView.ViewHolder(box) {
        var item: Item? = null
        private val name = TextView(c).apply { textSize = 15f; setTextColor(col(R.color.text)); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        private val info = TextView(c).apply { textSize = 13f; maxLines = 3; setPadding(0, px(3), 0, 0) }
        private val bar = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressTintList = android.content.res.ColorStateList.valueOf(col(R.color.accent)) }
        private val main = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; isFocusable = true; isClickable = true; setPadding(px(14), px(12), px(14), px(12)); setBackgroundResource(R.drawable.bg_card)
            addView(name); addView(info); addView(bar, LinearLayout.LayoutParams(-1, px(6)).apply { topMargin = px(6) })
            setOnClickListener { item?.let { if (picking) pick(it) else act(it) } }
            setOnLongClickListener { item?.let { pick(it) }; true }
        }
        private fun btn(c: Context, click: (Item) -> Unit) = ImageButton(c).apply {
            setBackgroundResource(R.drawable.bg_chip_btn); setColorFilter(android.graphics.Color.WHITE); isFocusable = true
            setOnClickListener { item?.let(click) }
        }
        private val go = btn(c) { act(it) }
        private val up = btn(c) { toCloud(it) }.apply { setImageResource(R.drawable.ic_upload); contentDescription = "На домашний сервер" }
        private val more = btn(c) { menu(it) }.apply { setImageResource(R.drawable.ic_more_vert); contentDescription = "Действия" }

        init {
            box.gravity = Gravity.CENTER_VERTICAL; box.layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(px(4), px(4), px(4), px(4)) }
            box.addView(main, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(go, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(8) })
            box.addView(up, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(6) })
            box.addView(more, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(6) })
        }

        fun bind(i: Item) {
            item = i
            val on = i.id in picked
            val t0 = if (on) "✓ " + i.name else i.name
            if (name.text.toString() != t0) name.text = t0
            main.backgroundTintList = if (on) android.content.res.ColorStateList.valueOf(0xFF2E7D32.toInt()) else null
            for (b in listOf(go, more)) b.visibility = if (picked.isEmpty()) View.VISIBLE else View.GONE
            val t = i.line(); if (info.text.toString() != t) info.text = t
            info.setTextColor(if (i.state == St.ERROR || i.cloud == Downloads.Cl.ERROR) 0xFFFF8A80.toInt() else col(R.color.text2))
            val sending = i.state == St.DONE && i.cloud == Downloads.Cl.SEND
            val p = if (sending) i.cloudPct else i.percent()
            bar.visibility = if (i.state == St.DONE && !sending) View.GONE else View.VISIBLE
            up.visibility = if (cloud && movable(i) && picked.isEmpty()) View.VISIBLE else View.GONE
            bar.isIndeterminate = (sending && p < 0) || (i.state == St.RUNNING && p < 0) || (i.state == St.PREP && i.note.isNotEmpty())
            bar.progress = p.coerceAtLeast(0)
            val busy = i.state == St.RUNNING || i.state == St.QUEUED || i.state == St.PREP
            go.setImageResource(if (busy) R.drawable.ic_pause else if (i.state == St.DONE) R.drawable.ic_play else R.drawable.ic_download)
            go.contentDescription = if (busy) "Пауза" else if (i.state == St.DONE) "Смотреть" else "Продолжить"
        }
    }

    private fun act(i: Item) {
        when (i.state) {
            St.RUNNING, St.QUEUED, St.PREP -> Downloads.pause(i)
            St.PAUSED, St.ERROR -> Downloads.resume(i)
            St.DONE -> play(i)
        }
        refresh()
    }

    private fun play(i: Item) {
        val c = requireContext()
        val there = i.away || runCatching { c.contentResolver.openFileDescriptor(Uri.parse(i.uri), "r")?.use { true } }.getOrNull() == true
        if (!there) { Toast.makeText(c, "Файла больше нет на устройстве", Toast.LENGTH_LONG).show(); menu(i); return }
        // готовые видео — плейлистом: «Дальше» включит следующее
        val ready = rows.filter { it.state == St.DONE }
        PlayerActivity.open(c, ready.map { it.uri }, ready.map { it.name }, ready.indexOf(i).coerceAtLeast(0))
    }

    private fun menu(i: Item) {
        val c = requireContext()
        val o = ArrayList<Pair<String, () -> Unit>>()
        when (i.state) {
            St.DONE -> o += "Смотреть" to { play(i) }
            St.RUNNING -> o += "Пауза" to { Downloads.pause(i) }
            St.QUEUED, St.PREP -> { o += "Качать следующим" to { Downloads.first(i) }; o += "Пауза" to { Downloads.pause(i) } }
            else -> { o += "Продолжить" to { Downloads.resume(i) }; o += "Качать следующим" to { Downloads.first(i) } }
        }
        o += "Выбрать несколько" to { pick(i) }
        if (i.referer.startsWith("http")) o += "Открыть страницу сайта" to { startActivity(android.content.Intent(c, WebPlayerActivity::class.java).putExtra("url", i.referer)) }
        if (cloud && movable(i)) o += (if (i.cloud == Downloads.Cl.ERROR) "Отправить на сервер ещё раз" else "Перенести на домашний сервер") to { toCloud(i) }
        if (i.cloud == Downloads.Cl.WAIT || i.cloud == Downloads.Cl.SEND) o += (if (i.state == St.DONE) "Не отправлять на сервер" else "Оставить на устройстве, на сервер не отправлять") to { Downloads.stopCloud(i) }
        if (i.away) o += "Убрать из списка (файл останется на сервере)" to { Downloads.remove(i, false) }
        else if (i.state == St.DONE) o += "Убрать из списка (файл останется)" to { Downloads.remove(i, false) }
        if (!i.away) o += (if (i.state == St.DONE) "Удалить файл" else "Отменить и удалить") to {
            MaterialAlertDialogBuilder(c).setTitle("Удалить «${i.name}»?").setMessage(if (i.state == St.DONE) if (i.cloud == Downloads.Cl.DONE) "Файл будет удалён с устройства. На сервере он останется." else "Файл будет удалён с устройства." else "Скачанная часть будет удалена.")
                .setNegativeButton("Нет", null).setPositiveButton("Удалить") { _, _ -> Downloads.remove(i, true); refresh() }.show()
            Unit
        }
        MaterialAlertDialogBuilder(c).setTitle(i.name).setItems(o.map { it.first }.toTypedArray()) { _, w -> o[w].second(); refresh() }.show()
    }
}

/** Телефон: переключатель «Файлы | Загрузки» (в нижнем меню больше пяти вкладок не помещается). */
fun Fragment.filesTabs(c: Context, now: String): View {
    val d = c.resources.displayMetrics.density
    fun px(v: Int) = (v * d).toInt()
    return LinearLayout(c).apply {
        setPadding(px(16), px(6), px(16), px(6))
        listOf("files" to "Файлы", "downloads" to "Загрузки").forEach { (id, t) ->
            addView(TextView(c).apply {
                text = t; textSize = 15f; gravity = Gravity.CENTER; setPadding(px(8), px(9), px(8), px(9)); isFocusable = true; isClickable = true
                setTextColor(android.graphics.Color.WHITE)
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 20 * d; setColor(if (id == now) ContextCompat.getColor(c, R.color.accent) else 0x22FFFFFF) }
                setOnClickListener { if (id != now) (activity as? MainActivity)?.openTab(id) }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (id == "downloads") marginStart = px(8) })
        }
    }
}
