package com.kino.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.kino.app.R
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount

/**
 * Запись «Сообщества» точь-в-точь как в приложении YouTube (телефон/планшет):
 * аватар, канал, «7 часов назад», ⋮; текст с «…Читать дальше»; фото во всю ширину,
 * листаются вбок, «1/10» в углу и точки снизу; 👍 число · 👎 · ↗ · 💬 число. Ниже — тонкий разделитель.
 */
object PostView {
    private const val GRAY = 0xFFAAAAAA.toInt()
    private const val WHITE = 0xFFF1F1F1.toInt()

    fun make(a: Activity, p: YtAccount.Post, fallbackAvatar: String? = null, fallbackName: String = "",
             onChannel: ((YtAccount.Post) -> Unit)? = null): View {
        val d = a.resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        fun tv(t: CharSequence, size: Float, color: Int = WHITE, bold: Boolean = false) = TextView(a).apply {
            text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        val toCh = View.OnClickListener { if (p.channelUrl.isNotBlank()) (onChannel?.invoke(p) ?: YtChannelActivity.openAny(a, p.channelUrl)) }

        val wrap = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(16f), 0, px(6f)) }
        // шапка: аватар 48 · имя / время · ⋮
        val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), 0, px(2f), 0) }
        val av = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; setBackgroundColor(0xFF272727.toInt())
            outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) } }
            setOnClickListener(toCh) }
        ImageLoader.load(av, p.avatar ?: fallbackAvatar)
        head.addView(av, LinearLayout.LayoutParams(px(44f), px(44f)).apply { marginEnd = px(14f) })
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setOnClickListener(toCh) }
        col.addView(tv(p.channel.ifBlank { fallbackName }, 15f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        col.addView(tv(p.time, 13.5f, GRAY).apply { setPadding(0, px(2f), 0, 0) })
        head.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(ImageView(a).apply { setImageResource(R.drawable.ic_more_vert); setColorFilter(WHITE); scaleType = ImageView.ScaleType.CENTER
            setOnClickListener { menu(a, p, onChannel) } }, LinearLayout.LayoutParams(px(44f), px(44f)))
        box.addView(head)

        // текст: до 2 строк и «…Читать дальше»; нажатие — целиком
        if (p.text.isNotBlank()) {
            val t = tv(p.text, 16f).apply { setLineSpacing(0f, 1.12f); setPadding(px(16f), px(12f), px(16f), 0) }
            t.setOnClickListener { t.maxLines = Int.MAX_VALUE; t.text = p.text }
            box.addView(t, LinearLayout.LayoutParams(-1, -2))
            t.post {
                val l = t.layout ?: return@post
                if (l.lineCount <= 2) return@post
                val more = "…Читать дальше"
                val start = l.getLineStart(1); val end = l.getLineEnd(1)
                val avail = t.width - t.totalPaddingLeft - t.totalPaddingRight - t.paint.measureText(more) - px(6f)
                val second = TextUtils.ellipsize(p.text.substring(start, end).trimEnd('\n'), t.paint, avail, TextUtils.TruncateAt.END).toString().removeSuffix("…")
                t.text = SpannableStringBuilder(p.text.substring(0, start)).append(second).append(more).apply {
                    setSpan(ForegroundColorSpan(GRAY), length - more.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(StyleSpan(Typeface.BOLD), length - more.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }

        // фото во всю ширину экрана: листаются, «1/10» в углу, точки снизу
        val pics = p.images.ifEmpty { listOfNotNull(p.videoUrl?.let { YouTube.videoId(it) }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }) }
        if (pics.isNotEmpty()) {
            val w = a.resources.displayMetrics.widthPixels
            val frame = FrameLayout(a)
            val pager = RecyclerView(a).apply {
                layoutManager = LinearLayoutManager(a, RecyclerView.HORIZONTAL, false); itemAnimator = null
                PagerSnapHelper().attachToRecyclerView(this)
            }
            val counter = tv("1/${pics.size}", 15f, Color.WHITE).apply { setPadding(px(12f), px(5f), px(12f), px(5f))
                background = GradientDrawable().apply { setColor(0xCC1F1F1F.toInt()); cornerRadius = px(16f).toFloat() }
                visibility = if (pics.size > 1) View.VISIBLE else View.GONE }
            val isVideo = p.images.isEmpty()
            pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = pics.size
                override fun onCreateViewHolder(parent: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(ImageView(parent.context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF1A1A1A.toInt()) }) {}
                override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                    val iv = h.itemView as ImageView
                    iv.layoutParams = RecyclerView.LayoutParams(w, -1)
                    ImageLoader.load(iv, pics[i])
                    iv.setOnClickListener {
                        if (isVideo) PlayerActivity.open(a, listOf(p.videoUrl!!), listOf(p.videoTitle ?: "YouTube"), 0)
                        else ImageSave.viewer(a, p.images, i)
                    }
                    iv.setOnLongClickListener { if (!isVideo) ImageSave.menu(a, p.images[i]); true }
                }
            }
            // высота — по пропорциям первого фото (как в YouTube), пока не знаем — квадрат
            val h0 = if (isVideo) w * 9 / 16 else w
            frame.addView(pager, FrameLayout.LayoutParams(-1, h0))
            if (!isVideo) ImageLoader.loadBitmap(pics[0]) { bm ->
                if (bm != null && bm.width > 0) pager.post {
                    val h = (w.toLong() * bm.height / bm.width).toInt().coerceIn(w / 2, w * 5 / 4)
                    pager.layoutParams = (pager.layoutParams as FrameLayout.LayoutParams).apply { height = h }
                }
            }
            frame.addView(counter, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, px(12f), px(12f), 0) })
            if (isVideo) frame.addView(ImageView(a).apply { setImageResource(R.drawable.ic_play); setColorFilter(Color.WHITE)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()) }; setPadding(px(12f), px(12f), px(12f), px(12f)) },
                FrameLayout.LayoutParams(px(64f), px(64f), Gravity.CENTER))
            box.addView(frame, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14f) })
            if (isVideo && p.videoTitle != null) box.addView(tv(p.videoTitle, 15f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setPadding(px(16f), px(10f), px(16f), 0) })
            // точки: до 7, текущая — белая и крупнее, крайние — меньше (как в YouTube)
            if (pics.size > 1) {
                val dots = LinearLayout(a).apply { gravity = Gravity.CENTER; setPadding(0, px(12f), 0, 0) }
                fun paintDots(cur: Int) {
                    dots.removeAllViews()
                    val n = minOf(7, pics.size)
                    val first = (cur - 3).coerceIn(0, pics.size - n)
                    for (k in first until first + n) {
                        val edge = (k == first && first > 0) || (k == first + n - 1 && first + n < pics.size)
                        val sz = px(if (edge) 5f else 8f)
                        dots.addView(View(a).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL
                            setColor(if (k == cur) Color.WHITE else 0x66FFFFFF) } },
                            LinearLayout.LayoutParams(sz, sz).apply { setMargins(px(4f), 0, px(4f), 0); gravity = Gravity.CENTER_VERTICAL })
                    }
                }
                paintDots(0)
                pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrollStateChanged(rv: RecyclerView, st: Int) {
                        if (st != RecyclerView.SCROLL_STATE_IDLE) return
                        val i = (rv.layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()
                        if (i >= 0) { counter.text = "${i + 1}/${pics.size}"; paintDots(i) }
                    }
                })
                box.addView(dots)
            }
        }
        // опрос
        p.poll.forEach { c -> box.addView(tv(c, 15f).apply { setPadding(px(14f), px(12f), px(14f), px(12f))
            background = GradientDrawable().apply { setStroke(px(1f), 0x55FFFFFF); cornerRadius = px(10f).toFloat() } },
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16f), px(10f), px(16f), 0) }) }

        // 👍 2,1 тыс.  👎 ……… ↗  💬 76
        val foot = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(8f), px(6f), px(8f), 0) }
        fun icon(res: Int, flip: Boolean = false, click: () -> Unit) = ImageView(a).apply { setImageResource(res); setColorFilter(WHITE); scaleType = ImageView.ScaleType.CENTER
            if (flip) { rotation = 180f; scaleX = -1f }
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), null, null)
            setOnClickListener { click() } }
        // 👍/👎 — как в аккаунте YouTube: нажатая — залитая; нажатие отправляется на YouTube
        val st = votes.getOrPut(p.postId.ifBlank { p.text.take(40) }) { intArrayOf(if (p.liked) 1 else if (p.disliked) -1 else 0) }
        val base = p.likes.trim().toIntOrNull()?.let { it - (if (p.liked) 1 else 0) }
        val likeIc = icon(R.drawable.ic_yt_like) {}.apply { contentDescription = "Нравится" }
        val dislikeIc = icon(R.drawable.ic_yt_like, flip = true) {}.apply { contentDescription = "Не нравится" }
        val likeN = tv(p.likes, 15f)
        fun paint() {
            likeIc.setImageResource(if (st[0] == 1) R.drawable.ic_thumb_up else R.drawable.ic_yt_like)
            dislikeIc.setImageResource(if (st[0] == -1) R.drawable.ic_thumb_up else R.drawable.ic_yt_like)
            if (base != null) likeN.text = (base + if (st[0] == 1) 1 else 0).toString()
        }
        fun vote(to: Int) {
            if (!YtAccount.signedIn()) { android.widget.Toast.makeText(a, "Войдите в аккаунт YouTube — тогда отметка сохранится и на YouTube", android.widget.Toast.LENGTH_LONG).show(); return }
            val was = st[0]
            val now = if (was == to) 0 else to
            // какие команды сайта нужны: снять прежнюю отметку и/или поставить новую
            val acts = ArrayList<String>()
            if (now == 1) acts += p.likeOn else if (now == -1) acts += p.dislikeOn
            else if (was == 1) acts += p.likeOff else if (was == -1) acts += p.dislikeOff
            if (acts.any { it.isBlank() }) { android.widget.Toast.makeText(a, "YouTube не дал отметить эту запись", android.widget.Toast.LENGTH_SHORT).show(); return }
            st[0] = now; paint()
            likeIc.animate().scaleX(1.25f).scaleY(1.25f).setDuration(120).withEndAction { likeIc.animate().scaleX(1f).scaleY(1f).setDuration(120).start() }.start()
            Thread {
                val r = runCatching { acts.forEach { YtAccount.postVote(it) } }
                if (r.isFailure) a.runOnUiThread { st[0] = was; paint()
                    android.widget.Toast.makeText(a, "YouTube не принял: ${r.exceptionOrNull()?.message}", android.widget.Toast.LENGTH_SHORT).show() }
            }.start()
        }
        likeIc.setOnClickListener { vote(1) }
        dislikeIc.setOnClickListener { vote(-1) }
        paint()
        foot.addView(likeIc, LinearLayout.LayoutParams(px(44f), px(44f)))
        if (p.likes.isNotBlank()) foot.addView(likeN, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(14f) })
        foot.addView(dislikeIc, LinearLayout.LayoutParams(px(44f), px(44f)))
        foot.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        foot.addView(icon(R.drawable.ic_yt_share) { share(a, p) }, LinearLayout.LayoutParams(px(44f), px(44f)).apply { marginEnd = px(10f) })
        foot.addView(icon(R.drawable.ic_yt_comment) { open(a, p) }, LinearLayout.LayoutParams(px(44f), px(44f)))
        if (p.comments.isNotBlank()) foot.addView(tv(p.comments, 15f).apply { setPadding(0, 0, px(8f), 0) })
        box.addView(foot)
        wrap.addView(box)
        wrap.addView(View(a).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, px(1f)))
        return wrap
    }

    /** отметки, поставленные в этой сессии (запись перерисовалась — состояние то же) */
    private val votes = HashMap<String, IntArray>()

    private fun link(p: YtAccount.Post) = if (p.postId.isNotBlank()) "https://www.youtube.com/post/${p.postId}" else p.videoUrl ?: p.channelUrl

    private fun share(a: Activity, p: YtAccount.Post) {
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link(p)), "Поделиться"))
    }

    /** 💬 — запись на сайте YouTube (там комментарии) */
    private fun open(a: Activity, p: YtAccount.Post) {
        if (p.postId.isBlank()) return
        a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", link(p)))
    }

    private fun menu(a: Activity, p: YtAccount.Post, onChannel: ((YtAccount.Post) -> Unit)?) {
        val items = arrayListOf(YtSheet.Item(R.drawable.ic_share, "Поделиться") { share(a, p) })
        if (p.postId.isNotBlank()) items += YtSheet.Item(R.drawable.ic_comment, "Комментарии") { open(a, p) }
        if (p.channelUrl.isNotBlank()) items += YtSheet.Item(R.drawable.ic_people, "Перейти на канал") { onChannel?.invoke(p) ?: YtChannelActivity.openAny(a, p.channelUrl) }
        p.images.firstOrNull()?.let { img -> items += YtSheet.Item(R.drawable.ic_download, "Сохранить фото") { ImageSave.save(a, img) } }
        YtSheet.menu(a, items)
    }
}
