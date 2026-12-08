package com.kino.app.ui.tv

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.leanback.app.SearchSupportFragment
import androidx.leanback.app.VerticalGridSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.ObjectAdapter
import androidx.leanback.widget.OnItemViewClickedListener
import androidx.leanback.widget.VerticalGridPresenter
import com.kino.app.data.Repo
import com.kino.app.data.Title
import com.kino.app.ui.Sort
import com.kino.app.ui.sortTitles

/** Поиск по каталогу (клавиатура пульта или голос). */
class TvSearchActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null)
            supportFragmentManager.beginTransaction().replace(android.R.id.content, TvSearchFragment()).commit()
    }

    override fun onSearchRequested(): Boolean {
        (supportFragmentManager.findFragmentById(android.R.id.content) as? TvSearchFragment)?.startRecognition()
        return true
    }
}

class TvSearchFragment : SearchSupportFragment(), SearchSupportFragment.SearchResultProvider {
    private val rows = ArrayObjectAdapter(ListRowPresenter())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setSearchResultProvider(this)
        // голосовой поиск лаунчера: сразу ищем сказанное
        (activity?.intent?.getStringExtra("query") ?: activity?.intent?.getStringExtra(android.app.SearchManager.QUERY))?.takeIf { it.isNotBlank() }?.let { q ->
            view?.post { setSearchQuery(q, true) } ?: android.os.Handler(android.os.Looper.getMainLooper()).post { setSearchQuery(q, true) }
        }
        setOnItemViewClickedListener(OnItemViewClickedListener { _, item, _, _ ->
            if (item is Title) startActivity(Intent(requireContext(), TvDetailsActivity::class.java).putExtra("id", item.id))
        })
    }

    override fun getResultsAdapter(): ObjectAdapter = rows

    override fun onQueryTextChange(newQuery: String): Boolean { search(newQuery); return true }

    override fun onQueryTextSubmit(query: String): Boolean { search(query); return true }

    private fun search(q: String) {
        rows.clear()
        val found = Repo.search(q)
        if (found.isEmpty()) return
        val series = found.filter { !it.isMovie }
        val movies = found.filter { it.isMovie }
        fun add(id: Long, name: String, list: List<Title>) {
            if (list.isEmpty()) return
            val a = ArrayObjectAdapter(TitleCardPresenter())
            list.forEach { a.add(it) }
            rows.add(ListRow(HeaderItem(id, name), a))
        }
        add(1, "Сериалы (${series.size})", series)
        add(2, "Фильмы (${movies.size})", movies)
    }
}

/** Весь каталог сеткой; сортировка — как на телефоне («Каталог» → ↕). */
class TvGridActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null)
            supportFragmentManager.beginTransaction().replace(android.R.id.content, TvGridFragment()).commit()
    }
}

class TvGridFragment : VerticalGridSupportFragment() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = requireContext()
        val sort = runCatching {
            Sort.valueOf(c.getSharedPreferences("settings", 0).getString("sort_home", Sort.ADDED.name)!!)
        }.getOrDefault(Sort.ADDED)
        title = "Весь каталог · ${sort.label}"
        gridPresenter = VerticalGridPresenter().apply { numberOfColumns = 6 }
        onItemViewClickedListener = OnItemViewClickedListener { _, item, _, _ ->
            if (item is Title) startActivity(Intent(c, TvDetailsActivity::class.java).putExtra("id", item.id))
        }
    }

    override fun onResume() {
        super.onResume()
        val sort = runCatching {
            Sort.valueOf(requireContext().getSharedPreferences("settings", 0).getString("sort_home", Sort.ADDED.name)!!)
        }.getOrDefault(Sort.ADDED)
        val a = ArrayObjectAdapter(TitleCardPresenter())
        sortTitles(Repo.titles, sort).forEach { a.add(it) }
        adapter = a
    }
}
