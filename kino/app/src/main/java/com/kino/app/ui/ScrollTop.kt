package com.kino.app.ui

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Повторное нажатие на вкладку — быстро наверх, как в YouTube: издалека сперва прыжок, потом плавный докат. */
object ScrollTop {
    fun toTop(root: View?): Boolean {
        val v = find(root) ?: return false
        when (v) {
            is RecyclerView -> {
                val lm = v.layoutManager as? LinearLayoutManager
                val first = lm?.findFirstVisibleItemPosition() ?: 0
                if (first > 8) v.scrollToPosition(8)
                v.smoothScrollToPosition(0)
            }
            is NestedScrollView -> { if (v.scrollY > v.height * 3) v.scrollTo(0, v.height * 2); v.smoothScrollTo(0, 0) }
            is ScrollView -> { if (v.scrollY > v.height * 3) v.scrollTo(0, v.height * 2); v.smoothScrollTo(0, 0) }
        }
        return true
    }

    /** главная вертикальная прокрутка экрана: первая видимая, что умеет листаться вверх/вниз */
    private fun find(v: View?): View? {
        if (v == null || v.visibility != View.VISIBLE) return null
        val vertical = when (v) {
            is RecyclerView -> (v.layoutManager as? LinearLayoutManager)?.orientation != RecyclerView.HORIZONTAL
            is NestedScrollView, is ScrollView -> true
            else -> false
        }
        if (vertical) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
        return null
    }
}
