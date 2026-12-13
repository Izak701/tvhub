package com.kino.app.player

import android.content.Context
import com.kino.app.data.YtStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Записи «Сообщества» для телефона/планшета, как в YouTube: от каналов из подписок и от похожих
 * (каналы из рекомендаций), плюс те, что YouTube сам кладёт на «Главную». Кэш на 20 минут.
 */
object YtCommunity {
    @Volatile private var cache: List<YtAccount.Post> = emptyList()
    @Volatile private var at = 0L
    fun reset() { cache = emptyList(); at = 0L }
    /** каналы ролика из рекомендаций — источник «похожих» записей */
    @Volatile var recChannels: List<YouTube.Chan> = emptyList()

    fun cached(): List<YtAccount.Post> = if (System.currentTimeMillis() - at < 20 * 60_000L) cache else emptyList()

    @Synchronized fun feed(ctx: Context, force: Boolean = false): List<YtAccount.Post> {
        if (!force) cached().takeIf { it.isNotEmpty() }?.let { return it }
        val subs = YtStore.subs(ctx).shuffled().take(14)
        val subKeys = subs.map { it.url }.toHashSet()
        val rec = recChannels.filter { it.url !in subKeys }.distinctBy { it.url }.shuffled().take(10)
        val pool = Executors.newFixedThreadPool(4)
        val lists = try {
            (subs.map { it to true } + rec.map { it to false }).map { (ch, sub) ->
                pool.submit<List<YtAccount.Post>> {
                    val id = YtAccount.channelId(ch.url) ?: return@submit emptyList()
                    YtAccount.channelPosts(id).take(if (sub) 3 else 2).map { if (it.avatar == null) it.copy(avatar = ch.avatar) else it }
                }
            }.map { f -> runCatching { f.get(25, TimeUnit.SECONDS) }.getOrDefault(emptyList()) }
        } finally { pool.shutdownNow() }
        val all = (YtAccount.homePosts + lists.flatten())
        android.util.Log.i("KinoYT", "community subs=${subs.size} rec=${rec.size} home=${YtAccount.homePosts.size} posts=${lists.map { it.size }}")
        val seen = HashSet<String>()
        val out = all.filter { seen.add(it.channelUrl + "|" + it.text.take(60) + "|" + it.images.firstOrNull()) }
            .sortedBy { age(it.time) }
        // свежие сверху, но вперемешку по каналам — как лента YouTube
        val mixed = ArrayList<YtAccount.Post>()
        val byCh = out.groupBy { it.channelUrl }.values.map { ArrayDeque(it) }
        while (byCh.any { it.isNotEmpty() }) byCh.forEach { q -> q.removeFirstOrNull()?.let { mixed += it } }
        if (mixed.isNotEmpty()) { cache = mixed; at = System.currentTimeMillis() }
        android.util.Log.i("KinoYT", "community n=${mixed.size}")
        return mixed
    }

    /** «3 дня назад» → минуты */
    fun age(t: String): Long {
        val n = Regex("\\d+").find(t)?.value?.toLongOrNull() ?: 1
        val l = t.lowercase()
        return n * when {
            "мин" in l || "minute" in l -> 1L; "час" in l || "hour" in l -> 60L; "дн" in l || "день" in l || "day" in l -> 1440L
            "недел" in l || "week" in l -> 10080L; "месяц" in l || "month" in l -> 43200L; "год" in l || "лет" in l || "year" in l -> 525600L
            else -> 999999L
        }
    }
}
