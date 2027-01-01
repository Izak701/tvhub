package com.kino.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kino.app.R
import com.kino.app.data.YtStore
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount
import com.kino.app.player.YtPlaylist

/**
 * Плейлист изнутри — как в приложении YouTube: фон в цвет обложки, большая обложка, название, автор (→ канал),
 * «Плейлист • 34 видео • 25 877 просмотров», «▶ Воспроизвести все» + 🔖 ↗ ⬇, список роликов с полоской просмотра.
 */
class YtPlaylistActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context, urlOrId: String) {
            ctx.startActivity(Intent(ctx, YtPlaylistActivity::class.java).putExtra("id", YtPlaylist.idOf(urlOrId))
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private fun px(v: Float) = (v * resources.displayMetrics.density).toInt()
    private val wide by lazy { resources.displayMetrics.widthPixels / resources.displayMetrics.density >= 600 }
    private val BG = 0xFF0F0F0F.toInt()
    private val GRAY = 0xFFAAAAAA.toInt()
    private val WHITE = 0xFFF1F1F1.toInt()

    private var id = ""
    private var header: YtPlaylist.Header? = null
    private var vids: List<YouTube.Vid> = emptyList()
    private var next: String? = null
    private var loadingMore = false
    private var tint = 0xFF2B2B40.toInt()
    private var editable = false
    private lateinit var swipe: androidx.swiperefreshlayout.widget.SwipeRefreshLayout

    private lateinit var list: RecyclerView
    private lateinit var bgView: View
    private lateinit var barTitle: TextView
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra("id").orEmpty()
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
        window.navigationBarColor = BG
        val root = FrameLayout(this).apply { setBackgroundColor(BG) }
        bgView = View(this)
        root.addView(bgView, FrameLayout.LayoutParams(-1, -1))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(4f), 0, px(4f), 0) }
        bar.addView(icon(R.drawable.ic_back, "Назад") { finish() }, LinearLayout.LayoutParams(px(48f), px(48f)))
        barTitle = TextView(this).apply { setTextColor(WHITE); textSize = 18f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; alpha = 0f
            setPadding(px(12f), 0, px(8f), 0) }
        bar.addView(barTitle, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(icon(R.drawable.ic_search, "Поиск") { YtChannelActivity.navTo = "search"; startActivity(Intent(this, YouTubeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish() }, LinearLayout.LayoutParams(px(48f), px(48f)))
        bar.addView(icon(R.drawable.ic_more_vert, "Ещё") { menu() }, LinearLayout.LayoutParams(px(48f), px(48f)))
        col.addView(bar, LinearLayout.LayoutParams(-1, px(56f)))
        list = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@YtPlaylistActivity); itemAnimator = null
            adapter = this@YtPlaylistActivity.adapter; clipToPadding = false; setPadding(0, 0, 0, px(16f)) }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val lm = rv.layoutManager as LinearLayoutManager
                val h = lm.findViewByPosition(0)
                barTitle.alpha = if (lm.findFirstVisibleItemPosition() > 0) 1f else h?.let { (-it.top / (it.height * 0.6f)).coerceIn(0f, 1f) } ?: 1f
                bgView.translationY = (h?.top ?: -px(2000f)).toFloat()   // фон уезжает вместе с шапкой
                if (lm.findLastVisibleItemPosition() >= vids.size - 5) more()
            }
        })
        // потянуть вниз — обновить
        swipe = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this).apply {
            setColorSchemeColors(0xFFFF0033.toInt()); setProgressBackgroundColorSchemeColor(0xFF232327.toInt())
            setOnRefreshListener { next = null; load() }
            addView(list, ViewGroup.LayoutParams(-1, -1))
        }
        col.addView(swipe, LinearLayout.LayoutParams(-1, 0, 1f))
        swipeToRemove()
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        paintBg()
        load()
    }

    private fun icon(ic: Int, d: String, click: () -> Unit) = ImageView(this).apply {
        setImageResource(ic); setColorFilter(WHITE); contentDescription = d; scaleType = ImageView.ScaleType.CENTER; isClickable = true
        setOnClickListener { click() } }

    private fun round(r: Float) = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) } }
    private fun circle() = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) } }
    private fun tv(text: CharSequence, size: Float, color: Int = WHITE, bold: Boolean = false, medium: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        typeface = when { bold -> Typeface.DEFAULT_BOLD; medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL); else -> Typeface.DEFAULT }
    }

    /** фон — цвет обложки, затемнённый, к низу уходит в чёрный (как в YouTube) */
    private fun paintBg() {
        bgView.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(tint, mix(tint, BG, 0.55f), BG, BG))
        window.statusBarColor = tint
    }
    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 255) * (1 - t) + ((b shr s) and 255) * t).toInt()
        return Color.rgb(ch(16), ch(8), ch(0))
    }
    private fun tintFrom(bm: Bitmap): Int {
        val p = Bitmap.createScaledBitmap(bm, 1, 1, true).getPixel(0, 0)
        val hsv = FloatArray(3); Color.colorToHSV(p, hsv)
        hsv[1] = (hsv[1] * 0.9f).coerceIn(0.25f, 0.7f); hsv[2] = 0.42f
        return Color.HSVToColor(hsv)
    }

    private fun load() {
        Thread {
            val r = runCatching { YtPlaylist.open(id) }
            ui.post {
                if (isFinishing) return@post
                swipe.isRefreshing = false
                r.onSuccess { o ->
                    header = o.header; vids = o.items; next = o.next; barTitle.text = o.header.title; editable = o.editable
                    adapter.notifyDataSetChanged()
                    ImageLoader.loadBitmap(o.header.cover) { bm -> ui.post { if (bm != null && !isFinishing) runCatching { tint = tintFrom(bm); paintBg() } } }
                    // аватара автора в ответе нет — берём с его канала
                    if (o.header.ownerAvatar == null && o.header.ownerUrl.isNotBlank()) Thread {
                        val av = runCatching { com.kino.app.player.YtChannel.open(o.header.ownerUrl).header.avatar }.getOrNull()
                        if (av != null) ui.post { header = header?.copy(ownerAvatar = av); adapter.notifyItemChanged(0) }
                    }.start()
                }.onFailure { e -> Toast.makeText(this, "Не удалось открыть плейлист: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun more() {
        val t = next ?: return
        if (loadingMore) return
        loadingMore = true
        Thread {
            val r = runCatching { YtPlaylist.more(t) }
            ui.post {
                loadingMore = false
                r.onSuccess { (l, nx) ->
                    next = nx
                    val have = vids.map { it.url }.toHashSet()
                    val add = l.filter { it.url !in have }
                    if (add.isEmpty()) { next = null; return@onSuccess }
                    val from = vids.size + 1
                    vids = vids + add
                    adapter.notifyItemRangeInserted(from, add.size)
                }.onFailure { next = null }
            }
        }.start()
    }

    private fun playFrom(i: Int) {
        if (vids.isEmpty()) return
        val l = vids.take(300)
        YtWatchActivity.setList(l, header?.owner)
        PlayerActivity.open(this, l.map { it.url }, l.map { it.title }, i.coerceIn(0, l.lastIndex), listTitle = header?.title ?: "Плейлист")
    }

    private fun share() = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, "https://www.youtube.com/playlist?list=$id"), "Поделиться"))

    private fun savePlaylist() {
        if (!YtAccount.signedIn()) { Toast.makeText(this, "Войдите в аккаунт YouTube — плейлист сохранится в «Вы → Плейлисты»", Toast.LENGTH_LONG).show(); return }
        Thread {
            val r = runCatching { YtAccount.savePlaylist(id, true) }
            ui.post { Toast.makeText(this, if (r.isSuccess) "Сохранено в библиотеке" else "YouTube не принял: ${r.exceptionOrNull()?.message}", Toast.LENGTH_SHORT).show() }
        }.start()
    }

    private fun downloadAll() {
        val n = vids.size
        if (n == 0) return
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Скачать плейлист?")
            .setMessage("$n видео (до 720p) — по очереди, прогресс в уведомлениях. Это займёт место в памяти.")
            .setPositiveButton("Скачать") { _, _ ->
                com.kino.app.data.CloudStore.ask(this) { to ->
                    vids.forEach { v -> com.kino.app.player.DownloadService.start(this, v.url, v.title, "", 720, to) }
                    Toast.makeText(this, "Поставлено в очередь: $n", Toast.LENGTH_SHORT).show()
                }
            }.setNegativeButton("Отмена", null).show()
    }

    private fun menu() {
        YtSheet.menu(this, listOf(
            YtSheet.Item(R.drawable.ic_bookmark, "Сохранить в библиотеку") { savePlaylist() },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") { share() },
            YtSheet.Item(R.drawable.ic_download, "Скачать") { downloadAll() }))
    }

    /** убрать ролик из своего плейлиста: сразу из списка, на YouTube — в фоне; не вышло — вернуть на место */
    private fun remove(v: YouTube.Vid) {
        val i = vids.indexOf(v).takeIf { it >= 0 } ?: return
        val vid = YouTube.videoId(v.url) ?: return
        vids = vids.toMutableList().also { it.removeAt(i) }
        adapter.notifyItemRemoved(i + 1)
        adapter.notifyItemRangeChanged(i + 1, vids.size - i)
        val name = header?.title ?: "плейлиста"
        Thread {
            val r = runCatching { YtAccount.removeFromPlaylist(id, vid) }
            ui.post {
                if (isFinishing) return@post
                if (r.isSuccess) Toast.makeText(this, "Удалено из «$name»", Toast.LENGTH_SHORT).show()
                else {
                    vids = vids.toMutableList().also { it.add(i.coerceAtMost(it.size), v) }
                    adapter.notifyDataSetChanged()
                    Toast.makeText(this, "YouTube не удалил: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** свайп влево по ролику — «Удалить» или «Оставить», как в YouTube */
    private fun swipeToRemove() {
        val red = 0xFFCC1F1F.toInt()
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = px(15f).toFloat(); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        val bgPaint = android.graphics.Paint().apply { color = red }
        val trash = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_delete)?.mutate()?.apply { setTint(Color.WHITE) }
        androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(0, androidx.recyclerview.widget.ItemTouchHelper.LEFT) {
            override fun getSwipeDirs(rv: RecyclerView, h: RecyclerView.ViewHolder) =
                if (editable && h.bindingAdapterPosition > 0) androidx.recyclerview.widget.ItemTouchHelper.LEFT else 0
            override fun onMove(rv: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder) = false
            override fun getSwipeThreshold(h: RecyclerView.ViewHolder) = 0.35f
            override fun onSwiped(h: RecyclerView.ViewHolder, dir: Int) {
                val p = h.bindingAdapterPosition
                val v = vids.getOrNull(p - 1) ?: run { adapter.notifyItemChanged(p); return }
                androidx.appcompat.app.AlertDialog.Builder(this@YtPlaylistActivity)
                    .setTitle("Удалить из «${header?.title ?: "плейлиста"}»?").setMessage(v.title)
                    .setPositiveButton("Удалить") { _, _ -> remove(v) }
                    .setNegativeButton("Оставить") { _, _ -> adapter.notifyItemChanged(p) }
                    .setOnCancelListener { adapter.notifyItemChanged(p) }
                    .show()
            }
            override fun onChildDraw(c: android.graphics.Canvas, rv: RecyclerView, h: RecyclerView.ViewHolder, dX: Float, dY: Float, state: Int, active: Boolean) {
                val it = h.itemView
                if (dX < 0) {
                    c.drawRect(it.right + dX, it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat(), bgPaint)
                    val label = "Удалить"
                    val tw = paint.measureText(label)
                    val cy = (it.top + it.bottom) / 2f
                    val ic = px(24f)
                    val x = it.right - px(20f) - tw
                    c.drawText(label, x, cy + paint.textSize / 3, paint)
                    trash?.setBounds((x - px(8f) - ic).toInt(), (cy - ic / 2).toInt(), (x - px(8f)).toInt(), (cy + ic / 2).toInt())
                    if (it.right + dX < x - px(8f) - ic) trash?.draw(c)
                }
                super.onChildDraw(c, rv, h, dX, dY, state, active)
            }
        }).attachToRecyclerView(list)
    }

    private fun videoMenu(v: YouTube.Vid) {
        val later = YtStore.isLater(this, v.url)
        val items = arrayListOf<YtSheet.Item>()
        if (editable) items += YtSheet.Item(R.drawable.ic_delete, "Удалить из «${header?.title ?: "плейлиста"}»") { remove(v) }
        items += listOf(
            YtSheet.Item(R.drawable.ic_queue, "Добавить в очередь") { YtQueue.add(this, v) },
            YtSheet.Item(R.drawable.ic_yt_save, if (later) "Убрать из «Смотреть позже»" else "Сохранить в «Смотреть позже»") {
                Toast.makeText(this, if (YtStore.toggleLater(this, v)) "Добавлено в «Смотреть позже»" else "Убрано", Toast.LENGTH_SHORT).show() },
            Favs.ytItem(this, v),
            YtSheet.Item(R.drawable.ic_add, "Сохранить в плейлист") { YtSave.show(this, v) },
            YtSheet.Item(R.drawable.ic_download, "Скачать") { com.kino.app.player.DownloadService.start(this, v.url, v.title, "", ytHeight = 1080) },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, v.url), "Поделиться")) })
        if (v.channelUrl.isNotBlank()) items += YtSheet.Item(R.drawable.ic_people, "Перейти на канал") { YtChannelActivity.openAny(this, v.channelUrl) }
        YtSheet.menu(this, items)
    }

    // ---------------- шапка ----------------

    private fun headerView(): View {
        val h = header
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(8f), px(16f), px(12f)) }
        if (h == null) {
            box.addView(ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) },
                LinearLayout.LayoutParams(px(36f), px(36f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(120f) })
            return box
        }
        val coverW = if (wide) px(420f) else resources.displayMetrics.widthPixels - px(32f)
        val cover = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = round(px(12f).toFloat())
            setBackgroundColor(0x33FFFFFF); isClickable = true; setOnClickListener { playFrom(0) } }
        ImageLoader.load(cover, h.cover?.replace("hqdefault", "maxresdefault"))
        cover.postDelayed({ if (cover.drawable == null) ImageLoader.load(cover, h.cover) }, 2500)
        box.addView(cover, LinearLayout.LayoutParams(coverW, coverW * 9 / 16))
        box.addView(tv(h.title, 28f, bold = true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18f) })
        if (h.owner.isNotBlank()) {
            val o = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; isClickable = true
                setOnClickListener { YtChannelActivity.openAny(this@YtPlaylistActivity, h.ownerUrl) } }
            val av = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = circle(); setBackgroundColor(0x33FFFFFF) }
            ImageLoader.load(av, h.ownerAvatar)
            o.addView(av, LinearLayout.LayoutParams(px(26f), px(26f)).apply { marginEnd = px(10f) })
            o.addView(tv(h.owner, 15f, medium = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            box.addView(o, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12f) })
        }
        if (h.stats.isNotBlank()) box.addView(tv(h.stats, 14f, 0xCCF1F1F1.toInt()).apply { maxLines = 2 }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })
        // «▶ Воспроизвести все» + 🔖 ↗ ⬇
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val play = LinearLayout(this).apply { gravity = Gravity.CENTER; isClickable = true; setOnClickListener { playFrom(0) }
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = px(20f).toFloat() } }
        play.addView(ImageView(this).apply { setImageResource(R.drawable.ic_play); setColorFilter(Color.BLACK) }, LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginEnd = px(8f) })
        play.addView(tv("Воспроизвести все", 15f, Color.BLACK, medium = true))
        row.addView(play, LinearLayout.LayoutParams(0, px(40f), 1f))
        for ((ic, d, a) in listOf(Triple(R.drawable.ic_bookmark, "Сохранить", { savePlaylist() }), Triple(R.drawable.ic_yt_share, "Поделиться", { share() }),
            Triple(R.drawable.ic_download, "Скачать", { downloadAll() })))
            row.addView(ImageView(this).apply { setImageResource(ic); setColorFilter(Color.WHITE); contentDescription = d; scaleType = ImageView.ScaleType.CENTER
                isClickable = true; setOnClickListener { a() }
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) } },
                LinearLayout.LayoutParams(px(40f), px(40f)).apply { marginStart = px(8f) })
        box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16f) })
        return box
    }

    // ---------------- ролики ----------------

    private fun durText(sec: Long): String {
        if (sec <= 0) return ""
        val hh = sec / 3600; val m = sec % 3600 / 60; val s = sec % 60
        return if (hh > 0) "%d:%02d:%02d".format(hh, m, s) else "%d:%02d".format(m, s)
    }
    /** «6,2 тыс. просмотров · 3 года назад» → «▷6,2 тыс.   3 г. назад» — как в плейлисте YouTube */
    private fun meta(s: String): String {
        val parts = s.split(" · ").map { it.trim() }.filter { it.isNotBlank() }
        val views = parts.firstOrNull { it.contains("просмотр") || it.contains("view") }?.replace(Regex("\\s*просмотр\\S*|\\s*views?"), "")
        val ago = parts.firstOrNull { it.contains("назад") || it.contains("ago") }?.let { a ->
            " $a ".replace(Regex("\\s(год|года|лет)\\s"), " г. ").replace(Regex("\\sмесяц\\S*\\s"), " мес. ").replace(Regex("\\sнедел\\S*\\s"), " нед. ")
                .replace(Regex("\\s(дня|дней|день)\\s"), " дн. ").trim() }
        return listOfNotNull(views?.let { "▷$it" }, ago).joinToString("   ").ifBlank { s }
    }

    private fun row(v: YouTube.Vid, i: Int): View {
        val row = LinearLayout(this).apply { setPadding(px(16f), px(8f), px(4f), px(8f)); isClickable = true
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF), null, null)
            setOnClickListener { playFrom(vids.indexOf(v).coerceAtLeast(0)) }; setOnLongClickListener { videoMenu(v); true } }
        val w = if (wide) px(170f) else px(146f)
        val f = FrameLayout(this).apply { clipToOutline = true; outlineProvider = round(px(8f).toFloat()); setBackgroundColor(0x33FFFFFF) }
        f.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; ImageLoader.load(this, v.thumb) }, FrameLayout.LayoutParams(-1, -1))
        durText(v.duration).takeIf { it.isNotEmpty() }?.let { d -> f.addView(tv(d, 12f, Color.WHITE, medium = true).apply { setPadding(px(4f), px(1f), px(4f), px(1f))
            background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(4f).toFloat() } },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(6f), px(6f)) }) }
        val pr = v.progress.takeIf { it > 0 } ?: com.kino.app.data.Repo.savedPosition(v.url, v.title, "")?.let { p -> if (p.duration > 0) (p.position * 100 / p.duration).toInt() else -1 } ?: -1
        if (pr in 1..100) {
            val p = FrameLayout(this).apply { setBackgroundColor(0x66FFFFFF) }
            p.addView(View(this).apply { setBackgroundColor(0xFFFF0033.toInt()) }, FrameLayout.LayoutParams(w * pr / 100, -1))
            f.addView(p, FrameLayout.LayoutParams(-1, px(3f), Gravity.BOTTOM))
        }
        row.addView(f, LinearLayout.LayoutParams(w, w * 9 / 16))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14f), 0, 0, 0) }
        col.addView(tv(v.title, 15.5f, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        if (v.channel.isNotBlank()) col.addView(tv(v.channel, 13f, GRAY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            if (v.channelUrl.isNotBlank()) { isClickable = true; setOnClickListener { YtChannelActivity.openAny(this@YtPlaylistActivity, v.channelUrl) } } },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(3f) })
        val m = meta(v.dateText)
        if (m.isNotBlank()) col.addView(tv(m, 13f, GRAY).apply { maxLines = 1 }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(2f) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ImageView(this).apply { setImageResource(R.drawable.ic_yt_more_h); setColorFilter(WHITE); scaleType = ImageView.ScaleType.CENTER; isClickable = true
            setOnClickListener { videoMenu(v) } }, LinearLayout.LayoutParams(px(36f), px(28f)))
        return row
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = 1 + vids.size
        override fun getItemViewType(p: Int) = if (p == 0) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = object : RecyclerView.ViewHolder(FrameLayout(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(-1, -2) }) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            val f = h.itemView as FrameLayout
            f.removeAllViews()
            f.addView(if (p == 0) headerView() else row(vids[p - 1], p - 1), FrameLayout.LayoutParams(-1, -2))
        }
    }
}
