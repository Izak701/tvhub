package com.example.tvlauncher

import android.content.Context
import android.content.Intent
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections

data class AppInfo(
    val label: String,
    val pkg: String,
    val launch: Intent,
    val hasBanner: Boolean,
    val isAdd: Boolean = false,
    val isAll: Boolean = false,
    /** картинка карточки (обложка из Kino): http… или content://… */
    val image: String? = null
)

/** Цвет плиток полосы: градиент из двух цветов. null = баннеры как на Android TV. */
class TileStyle(val c1: Int, val c2: Int)

/** Иконки грузятся только для видимых плиток; в памяти держится не больше 48 штук. */
object IconStore {
    private val cache = LruCache<String, Drawable.ConstantState>(48)

    fun get(ctx: Context, app: AppInfo, banner: Boolean): Drawable? {
        val key = app.pkg + if (banner) "|b" else "|i"
        val cs = cache.get(key)
        if (cs != null) return cs.newDrawable(ctx.resources)
        val comp = app.launch.component ?: return null
        val pm = ctx.packageManager
        val d: Drawable? = try {
            if (banner) pm.getActivityBanner(comp) else pm.getActivityIcon(comp)
        } catch (e: Throwable) {
            null
        }
        if (d == null) return null
        val st = d.constantState
        if (st != null) cache.put(key, st)
        return d
    }

    fun clear() { cache.evictAll(); AppsPanel.clear() }
}

class AppAdapter(
    private val onClick: (AppInfo) -> Unit,
    private val onLong: (AppInfo, Int) -> Unit,
    private val onEdge: () -> Unit
) : RecyclerView.Adapter<AppAdapter.VH>() {

    private val items = ArrayList<AppInfo>()
    var style: TileStyle? = null

    fun submit(list: List<AppInfo>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun move(from: Int, to: Int) {
        Collections.swap(items, from, to)
        notifyItemMoved(from, to)
    }

    fun packages(): List<String> = items.filter { !it.isAdd && !it.isAll }.map { it.pkg }

    fun leadCount(): Int = items.count { it.isAll }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val frame: View = v.findViewById(R.id.frame)
        val icon: ImageView = v.findViewById(R.id.icon)
        val label: TextView = v.findViewById(R.id.label)
    }

    private fun grad(c1: Int, c2: Int) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(c1, c2))

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        val frame = v.findViewById<View>(R.id.frame)
        val ts = parent.context.getSharedPreferences("launcher", Context.MODE_PRIVATE).getInt("tile_scale", 100).coerceIn(50, 220) / 100f
        if (ts != 1f) {
            val dd = parent.resources.displayMetrics.density
            v.layoutParams = (v.layoutParams as ViewGroup.MarginLayoutParams).also { it.width = (128f * dd * ts).toInt() }
            frame.layoutParams = frame.layoutParams.also { it.width = (128f * dd * ts).toInt(); it.height = (72f * dd * ts).toInt() }
            v.findViewById<android.widget.TextView>(R.id.label).textSize = 11f * ts.coerceAtLeast(0.8f)
        }
        val radius = 14f * parent.resources.displayMetrics.density
        frame.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        frame.clipToOutline = true
        if (android.os.Build.VERSION.SDK_INT >= 26) { v.revealOnFocusHint = false; v.defaultFocusHighlightEnabled = false }
        val dens = parent.resources.displayMetrics.density
        val lbl = v.findViewById<TextView>(R.id.label)
        v.setOnFocusChangeListener { view, focused ->
            lbl.isSelected = focused  // бегущая строка, если подпись не помещается
            val s = if (focused) Anim.focusScale() else 1f
            val lift = if (focused) -Anim.lift() * dens else 0f
            view.animate().cancel()
            if (!Anim.enabled) {
                view.scaleX = s
                view.scaleY = s
                view.translationY = lift
            } else {
                view.animate().scaleX(s).scaleY(s).translationY(lift)
                    .setDuration(Anim.dur(200)).setInterpolator(Anim.focusInterp()).start()
            }
        }
        val vh = VH(v)
        v.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                event.action == KeyEvent.ACTION_DOWN &&
                event.repeatCount == 0 &&
                vh.bindingAdapterPosition == 0
            ) {
                onEdge()
                true
            } else false
        }
        return vh
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val a = items[position]
        val ctx = h.itemView.context
        h.label.text = a.label
        h.frame.foreground = Theme.tileFocus(ctx.resources.displayMetrics.density)
        val st = style
        if (a.isAdd || a.isAll) {
            h.icon.setImageResource(if (a.isAll) R.drawable.ic_apps else R.drawable.ic_add)
            h.icon.scaleType = ImageView.ScaleType.FIT_CENTER
            h.icon.setPadding(44, 14, 44, 14)
            h.frame.background = if (a.isAll) grad((Theme.accent and 0x00FFFFFF) or 0x66000000, 0x1AFFFFFF)
            else grad(0x33FFFFFF, 0x1AFFFFFF)
        } else if (!a.image.isNullOrBlank()) {
            // «Продолжить в Kino»: обложка видео на всю плитку
            h.icon.scaleType = ImageView.ScaleType.CENTER_CROP
            h.icon.setPadding(0, 0, 0, 0)
            h.frame.background = ColorDrawable(0xFF2B2D31.toInt())
            h.icon.setImageDrawable(null)
            h.icon.tag = a.image
            Thumbs.load(ctx, a.image) { b -> if (h.icon.tag == a.image) h.icon.setImageBitmap(b) }
        } else {
            var useBanner = st == null && a.hasBanner
            var dr: Drawable? = if (useBanner) IconStore.get(ctx, a, true) else null
            if (dr == null) {
                useBanner = false
                dr = IconStore.get(ctx, a, false)
            }
            h.icon.setImageDrawable(dr)
            if (useBanner) {
                h.icon.scaleType = ImageView.ScaleType.CENTER_CROP
                h.icon.setPadding(0, 0, 0, 0)
                h.frame.background = ColorDrawable(0xFF2B2D31.toInt())
            } else {
                h.icon.scaleType = ImageView.ScaleType.FIT_CENTER
                h.icon.setPadding(34, 10, 34, 10)
                h.frame.background = if (st != null) grad(st.c1, st.c2)
                else grad(0xFF4D5057.toInt(), 0xFF2B2D31.toInt())
            }
        }
        h.itemView.setOnClickListener { onClick(a) }
        h.itemView.setOnLongClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION && !items[p].isAdd && !items[p].isAll) onLong(items[p], p)
            true
        }
    }

    override fun onViewRecycled(holder: VH) {
        holder.icon.setImageDrawable(null)
        super.onViewRecycled(holder)
    }

    override fun getItemCount() = items.size
}
