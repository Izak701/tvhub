package com.kino.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.kino.app.R
import com.kino.app.data.ListStatus
import com.kino.app.data.Repo
import com.kino.app.data.Title

/** Сортировка каталога (общая для телефона и ТВ). */
enum class Sort(val label: String) {
    ADDED("Новые"), WATCHED("Недавно смотрел"), NAME("По названию"),
    YEAR_DESC("Год ↓"), YEAR_ASC("Год ↑"), RATING("Рейтинг")
}

fun sortTitles(list: List<Title>, s: Sort): List<Title> = when (s) {
    Sort.ADDED -> list.sortedByDescending { it.addedAt }
    Sort.WATCHED -> list.sortedByDescending { it.lastWatchedAt }
    Sort.NAME -> list.sortedBy { it.name.lowercase() }
    Sort.YEAR_DESC -> list.sortedByDescending { it.year.toIntOrNull() ?: 0 }
    Sort.YEAR_ASC -> list.sortedBy { it.year.toIntOrNull() ?: 9999 }
    Sort.RATING -> list.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 }
}

/** Главная (каталог с поиском, жанрами, годами, сортировкой) и Закладки. */
class ListFragment : Fragment(R.layout.fragment_list), Refreshable {
    companion object {
        const val MODE_HOME = "home"
        const val MODE_BOOKMARKS = "bookmarks"
        fun newInstance(mode: String) = ListFragment().apply { arguments = bundleOf("mode" to mode) }
    }

    private val isHome get() = requireArguments().getString("mode") == MODE_HOME
    private val homeTabs = listOf("Все", "Продолжить", "Сериалы", "Фильмы", "Избранное")
    private val statusTabs = ListStatus.values().filter { it != ListStatus.NONE }

    private var tabs: TabLayout? = null
    private var empty: TextView? = null
    private var search: EditText? = null
    private var fGenre: TextView? = null
    private var fYear: TextView? = null
    private var fSort: TextView? = null
    private var fReset: TextView? = null
    private val adapter = TitleAdapter { openTitle(requireContext(), it) }

    private var genre: String? = null
    /** null — все; иначе десятилетие («2010») или конкретный год («2014»). */
    private var yearFilter: String? = null
    private var sort = Sort.ADDED

    private fun prefs() = requireContext().getSharedPreferences("settings", Context.MODE_PRIVATE)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<TextView>(R.id.header).text = if (isHome) "Каталог" else "Закладки"
        view.findViewById<ImageButton>(R.id.addBtn).apply {
            visibility = if (isHome) View.VISIBLE else View.GONE
            setOnClickListener { startActivity(Intent(requireContext(), EditTitleActivity::class.java)) }
        }
        empty = view.findViewById(R.id.empty)
        view.findViewById<RecyclerView>(R.id.list).apply { setupGrid(); adapter = this@ListFragment.adapter }

        sort = runCatching { Sort.valueOf(prefs().getString("sort_$tagKey", Sort.ADDED.name)!!) }.getOrDefault(Sort.ADDED)
        fGenre = view.findViewById(R.id.fGenre)
        fYear = view.findViewById(R.id.fYear)
        fSort = view.findViewById(R.id.fSort)
        fReset = view.findViewById(R.id.fReset)
        fGenre?.setOnClickListener { pickGenre() }
        fYear?.setOnClickListener { pickYear() }
        fSort?.setOnClickListener { pickSort() }
        fReset?.setOnClickListener { genre = null; yearFilter = null; refresh() }

        search = view.findViewById<EditText>(R.id.searchField).also { f ->
            f.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = refresh()
            })
        }
        view.findViewById<ImageButton>(R.id.searchBtn).setOnClickListener { toggleSearch() }

        tabs = view.findViewById<TabLayout>(R.id.tabs).also { tl ->
            val names = if (isHome) homeTabs else statusTabs.map { it.label }
            names.forEach { tl.addTab(tl.newTab().setText(it)) }
            tl.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) = refresh()
                override fun onTabUnselected(tab: TabLayout.Tab) {}
                override fun onTabReselected(tab: TabLayout.Tab) {}
            })
        }
        refresh()
    }

    private val tagKey get() = if (isHome) "home" else "bm"

    private fun toggleSearch() {
        val f = search ?: return
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (f.visibility == View.VISIBLE) {
            f.setText(""); f.visibility = View.GONE
            imm.hideSoftInputFromWindow(f.windowToken, 0)
        } else {
            f.visibility = View.VISIBLE; f.requestFocus()
            imm.showSoftInput(f, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun pickGenre() {
        val all = Repo.allGenres()
        if (all.isEmpty()) { android.widget.Toast.makeText(requireContext(), "У тайтлов нет жанров — заполните их из TMDB (Ещё → Постеры и описания)", android.widget.Toast.LENGTH_LONG).show(); return }
        val items = listOf("Все") + all.map { g -> "$g (${Repo.titles.count { g in it.genreList }})" }
        MaterialAlertDialogBuilder(requireContext()).setTitle("Жанр")
            .setItems(items.toTypedArray()) { _, i -> genre = if (i == 0) null else all[i - 1]; refresh() }.show()
    }

    private fun pickYear() {
        val years = Repo.titles.mapNotNull { it.year.take(4).toIntOrNull() }.distinct().sortedDescending()
        if (years.isEmpty()) return
        val decades = years.map { it / 10 * 10 }.distinct()
        val values = mutableListOf<String?>(null)
        val labels = mutableListOf("Все")
        decades.forEach { d ->
            values += "d$d"; labels += "${d}-е"
            years.filter { it / 10 * 10 == d }.forEach { y -> values += "$y"; labels += "      $y" }
        }
        MaterialAlertDialogBuilder(requireContext()).setTitle("Год")
            .setItems(labels.toTypedArray()) { _, i -> yearFilter = values[i]; refresh() }.show()
    }

    private fun pickSort() {
        val all = Sort.values()
        MaterialAlertDialogBuilder(requireContext()).setTitle("Сортировка")
            .setSingleChoiceItems(all.map { it.label }.toTypedArray(), sort.ordinal) { d, i ->
                sort = all[i]; prefs().edit().putString("sort_$tagKey", sort.name).apply()
                d.dismiss(); refresh()
            }.show()
    }

    private fun matchYear(t: Title): Boolean {
        val f = yearFilter ?: return true
        val y = t.year.take(4).toIntOrNull() ?: return false
        return if (f.startsWith("d")) y / 10 * 10 == f.drop(1).toInt() else y == f.toInt()
    }

    override fun refresh() {
        val tl = tabs ?: return
        val pos = tl.selectedTabPosition.coerceAtLeast(0)
        val q = search?.text?.toString()?.trim().orEmpty()
        val base = if (q.isNotEmpty()) Repo.search(q) else Repo.titles
        var list: List<Title>
        if (isHome) {
            list = when (pos) {
                1 -> Repo.continueList().filter { it in base }
                2 -> base.filter { !it.isMovie }
                3 -> base.filter { it.isMovie }
                4 -> base.filter { it.favorite }
                else -> base
            }
            empty?.text = if (Repo.titles.isEmpty()) "Пока пусто.\nНажмите «+», чтобы добавить фильм или сериал со своими ссылками." else "Ничего не найдено"
        } else {
            statusTabs.forEachIndexed { i, s ->
                tl.getTabAt(i)?.text = "${s.label} (${Repo.titles.count { it.status == s }})"
            }
            list = base.filter { it.status == statusTabs[pos] }
            empty?.text = "В этом списке пусто"
        }
        list = list.filter { (genre == null || genre in it.genreList) && matchYear(it) }
        if (!(isHome && pos == 1)) list = sortTitles(list, sort)

        fGenre?.text = "Жанр: ${genre ?: "все"}"
        fYear?.text = "Год: " + when {
            yearFilter == null -> "все"
            yearFilter!!.startsWith("d") -> "${yearFilter!!.drop(1)}-е"
            else -> yearFilter
        }
        fSort?.text = "↕ ${sort.label}"
        fReset?.visibility = if (genre != null || yearFilter != null) View.VISIBLE else View.GONE

        adapter.submit(list)
        empty?.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }
}
