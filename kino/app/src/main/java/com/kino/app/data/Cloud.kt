package com.kino.app.data

import com.kino.app.DevErrors

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Облачная копия через GitHub: один приватный Gist «tvhub-sync» на все приложения семейства.
 * В нём файл kino.json — прогресс, история, «Продолжить просмотр», каталог, сайты.
 * Токен хранится только на устройстве (в настройках приложения), в репозиторий не попадает.
 */
object Cloud {
    private const val API = "https://api.github.com"
    private const val DESC = "tvhub-sync"
    private const val FILE = "kino.json"
    private lateinit var app: Context

    fun init(ctx: Context) { app = ctx.applicationContext }

    private fun prefs() = app.getSharedPreferences("cloud", Context.MODE_PRIVATE)
    fun token(): String = prefs().getString("token", "").orEmpty()
    fun gist(): String = prefs().getString("gist", "").orEmpty()
    fun user(): String = prefs().getString("user", "").orEmpty()
    fun lastSync(): Long = prefs().getLong("last", 0)
    fun lastError(): String = prefs().getString("error", "").orEmpty()
    fun signedIn() = ::app.isInitialized && token().isNotBlank()

    /** Вход: проверить токен и найти/создать Gist. Вызывать не из главного потока. @return логин GitHub */
    fun signIn(token: String): String {
        val t = token.trim()
        val me = JSONObject(req("GET", "/user", null, t))
        val login = me.optString("login")
        prefs().edit().putString("token", t).putString("user", login).remove("error").apply()
        val gid = findOrCreateGist()
        if (!Vault.has(app)) {
            // в аккаунте уже есть главное устройство — это становится дополнительным: ждём подтверждения кодом
            val g = JSONObject(req("GET", "/gists/$gid", null))
            val o = Devices.read { fileText(g, it) }
            // есть главное — или есть пароль восстановления (главное потеряно): ждём, можно восстановить паролем
            if (Devices.hasOtherMain(o, g.optJSONObject("files")?.has(STATE_ENC) == true) || g.optJSONObject("files")?.has(RECOVERY) == true) {
                val (_, txt) = Devices.request(o)
                writeFile(Devices.FILE, txt)
                prefs().edit().putString("error", "Ждёт подтверждения на главном устройстве").apply()
                return login
            }
            // иначе это первое устройство аккаунта — главное: на нём создаётся ключ шифрования.
            // Старую копию, зашифрованную ключом, которого ни у кого не осталось, убираем — начнём заново.
            if (g.optJSONObject("files")?.has(STATE_ENC) == true)
                req("PATCH", "/gists/$gid", JSONObject().put("files", JSONObject().put(STATE_ENC, JSONObject.NULL).put(FULL_ENC, JSONObject.NULL)).toString())
            Vault.ensure(app); Sync.setMain(true)
        }
        sync()
        return login
    }

    /**
     * Главного устройства больше нет (сброшено, потеряно): это устройство становится главным.
     * Прежняя копия зашифрована ключом, которого ни у кого не осталось, — её не удаляем, а откладываем
     * (переименовываем в «old-…»). Остальные устройства отключаются: подключить их заново кодом с этого.
     * Вызывать не из главного потока.
     */
    private const val RECOVERY = "kino-recovery.enc"

    /** Задан ли пароль восстановления (есть ли файл в Gist). Не из главного потока. */
    fun hasRecovery(): Boolean = runCatching {
        JSONObject(req("GET", "/gists/${findOrCreateGist()}", null)).optJSONObject("files")?.has(RECOVERY) == true
    }.getOrDefault(false).also { prefs().edit().putBoolean("recovery", it).apply() }

    fun recoveryKnown() = prefs().getBoolean("recovery", false)

    /** Главное: положить в Gist ключ под паролем восстановления. Не из главного потока. */
    fun setRecovery(pass: String) {
        val txt = Vault.sealRecovery(app, pass)
        findOrCreateGist(); writeFile(RECOVERY, txt)
        prefs().edit().putBoolean("recovery", true).apply()
    }

    /**
     * Новое устройство: вход в GitHub + пароль восстановления → ключ, все данные и роль главного
     * (прежнее главное, если живо, само станет дополнительным). @return false — неверный пароль. Не из главного потока.
     */
    fun recover(pass: String): Boolean {
        val gid = findOrCreateGist()
        val g = JSONObject(req("GET", "/gists/$gid", null))
        val rec = fileText(g, RECOVERY) ?: error("Пароль восстановления не задан")
        val key = Vault.openRecovery(rec, pass) ?: return false
        Vault.importKey(app, key)
        // сначала забрать всё с главного (каталог, настройки), потом становиться главным — иначе пустое устройство затрёт копию
        fileText(g, FULL_ENC)?.let { enc -> Vault.open(app, enc)?.let { t -> Sync.onMain { Sync.applyFull(JSONObject(t)) } } }
        fileText(g, STATE_ENC)?.let { enc -> Vault.open(app, enc)?.let { t -> runCatching { Sync.onMain { Sync.merge(JSONObject(t)) } } } }
        val o = Devices.recoverAsMain(Devices.read { fileText(g, it) })
        writeFile(Devices.FILE, o)
        Sync.setMain(true)
        prefs().edit().remove("error").putBoolean("recovery", true).apply()
        runCatching { sync() }
        Sync.onMain { Sync.onChanged?.invoke() }
        return true
    }

    fun takeOverMain() {
        val gid = findOrCreateGist()
        val g = JSONObject(req("GET", "/gists/$gid", null))
        val names = g.optJSONObject("files")?.keys()?.asSequence()?.toList().orEmpty()
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.US).format(java.util.Date())
        val files = JSONObject()
        for (n in listOf(STATE_ENC, FULL_ENC, RECOVERY)) if (n in names) files.put(n, JSONObject().put("filename", "old-$stamp-$n"))
        val o = Devices.takeOver(Devices.read { fileText(g, it) })
        files.put(Devices.FILE, JSONObject().put("content", o))
        req("PATCH", "/gists/$gid", JSONObject().put("files", files).toString())
        Vault.ensure(app); Sync.setMain(true)
        prefs().edit().remove("error").apply()
        sync()
    }

    /** Вход, присланный с другого устройства (главный поток). */
    fun adopt(token: String, gist: String) {
        prefs().edit().putString("token", token).putString("gist", gist).remove("error").apply()
        Thread {
            runCatching {
                val me = JSONObject(req("GET", "/user", null, token))
                prefs().edit().putString("user", me.optString("login")).apply()
                sync()
            }
        }.apply { isDaemon = true }.start()
    }

    fun signOut() = prefs().edit().clear().apply()

    private fun findOrCreateGist(): String {
        gist().takeIf { it.isNotBlank() }?.let { return it }
        // ищем свой Gist по описанию (до 300 последних)
        for (page in 1..3) {
            val arr = org.json.JSONArray(req("GET", "/gists?per_page=100&page=$page", null))
            if (arr.length() == 0) break
            for (i in 0 until arr.length()) {
                val g = arr.getJSONObject(i)
                if (g.optString("description") == DESC) {
                    prefs().edit().putString("gist", g.getString("id")).apply()
                    return g.getString("id")
                }
            }
        }
        val body = JSONObject()
            .put("description", DESC).put("public", false)
            .put("files", JSONObject().put("README.md", JSONObject().put("content",
                "Резервная копия приложений tvhub (Kino, Лаунчер, Пульт, Передача, Спектр). Не удаляйте.")))
        val g = JSONObject(req("POST", "/gists", body.toString()))
        prefs().edit().putString("gist", g.getString("id")).apply()
        return g.getString("id")
    }

    /**
     * Синхронизировать: скачать облачную копию, слить с местной, загрузить результат.
     * Вызывать не из главного потока. @return true, если на устройстве что-то изменилось.
     */
    private const val STATE_ENC = "kino-state.enc"
    private const val FULL_ENC = "kino-full.enc"

    private fun fileText(g: JSONObject, name: String): String? {
        val f = g.optJSONObject("files")?.optJSONObject(name) ?: return null
        return if (f.optBoolean("truncated")) get(f.getString("raw_url")) else f.optString("content")
    }

    /**
     * Синхронизировать через приватный Gist. Всё лежит там только в зашифрованном виде (ключ — на устройствах).
     *  • kino-state.enc — прогресс, история, сайты: сливаются со всех устройств;
     *  • kino-full.enc — от главного устройства: аккаунты, настройки, каталог; остальные применяют более свежую версию.
     * Работает через любой интернет — устройства не обязаны быть в одной сети.
     * Вызывать не из главного потока. @return true, если на устройстве что-то изменилось.
     */
    @Synchronized fun sync(): Boolean {
        if (!signedIn()) return false
        if (!Vault.has(app) && Devices.waitingCode() != null && pendingCheck() != "ok") return false
        if (Sync.isMain()) Vault.ensure(app)
        if (!Vault.has(app)) { prefs().edit().putString("error", "Нет ключа — сопрягите с главным устройством").apply(); return false }
        try {
            val id = findOrCreateGist()
            val g = JSONObject(req("GET", "/gists/$id", null))
            var changed = false
            var newHash: Int? = null
            val files = JSONObject()

            // 0) «Мои устройства»: отметиться; если отключили с главного — забыть ключ и вход
            val (dtxt, removed) = Devices.touch(Devices.read { fileText(g, it) })
            if (dtxt != null) files.put(Devices.FILE, JSONObject().put("content", dtxt))
            if (removed) {
                req("PATCH", "/gists/$id", JSONObject().put("files", JSONObject().put(Devices.FILE, JSONObject().put("content", dtxt))).toString())
                Sync.unpair()
                prefs().edit().putString("error", "Устройство отключено с главного").apply()
                Sync.onMain { Sync.onChanged?.invoke() }
                return true
            }

            // 1) общее состояние
            val remote = fileText(g, STATE_ENC)?.let { Vault.open(app, it) }?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (fileText(g, STATE_ENC) != null && remote == null) error("Копия в облаке зашифрована другим ключом — сопрягите устройство с главным заново")
            // старая незашифрованная копия: забираем данные и удаляем её
            fileText(g, FILE)?.let { old -> runCatching { JSONObject(old) }.getOrNull()?.let { changed = Sync.onMain { Sync.merge(it) } || changed } }
            if (g.optJSONObject("files")?.has(FILE) == true) files.put(FILE, JSONObject.NULL)
            if (remote != null) changed = Sync.onMain { Sync.merge(remote) } || changed
            val local = Sync.onMain { Sync.state() }
            if (remote == null || fingerprint(remote) != fingerprint(local))
                files.put(STATE_ENC, JSONObject().put("content", Vault.seal(app, local.toString())))

            // 2) всё с главного устройства
            if (Sync.isMain()) {
                val b = Sync.onMain { Sync.fullBundle() }
                val hash = JSONObject(b.toString()).apply { remove("at") }.toString().hashCode()
                if (hash != prefs().getInt("full_hash", 0) || g.optJSONObject("files")?.has(FULL_ENC) != true) {
                    files.put(FULL_ENC, JSONObject().put("content", Vault.seal(app, b.toString())))
                    newHash = hash
                }
            } else {
                val full = fileText(g, FULL_ENC)?.let { Vault.open(app, it) }?.let { runCatching { JSONObject(it) }.getOrNull() }
                val applied = app.getSharedPreferences("settings", Context.MODE_PRIVATE).getLong("full_at", 0)
                if (full != null && full.optLong("at") > applied) { Sync.onMain { Sync.applyFull(full) }; changed = true }
            }

            if (files.length() > 0) req("PATCH", "/gists/$id", JSONObject().put("files", files).toString())
            newHash?.let { prefs().edit().putInt("full_hash", it).apply() }
            prefs().edit().putLong("last", System.currentTimeMillis()).remove("error").apply()
            return changed
        } catch (e: Throwable) {
            val msg = when {
                e.message?.contains("401") == true -> "Токен не подходит или отозван"
                e.message?.contains("404") == true -> { prefs().edit().remove("gist").apply(); "Копия не найдена — будет создана заново" }
                else -> e.message ?: "нет связи"
            }
            prefs().edit().putString("error", msg).apply()
            throw e
        }
    }

    // ---------------- ошибки из режима разработчика ----------------

    /**
     * Добавить отчёт об ошибке в kino-errors.txt того же секретного gist (новые сверху, не больше ~200 КБ).
     * Текст уже очищен от ссылок с подписями, cookies и токенов (DevErrors.clean). Вызывать не из главного потока.
     */
    @Synchronized fun addErrorReport(text: String) {
        val id = findOrCreateGist()
        val g = JSONObject(req("GET", "/gists/$id", null))
        val old = fileText(g, ERRORS).orEmpty()
        val dev = android.os.Build.MODEL
        val all = ("##### $dev\n" + DevErrors.clean(text) + "\n\n" + old).take(200_000)
        req("PATCH", "/gists/$id", JSONObject().put("files", JSONObject().put(ERRORS, JSONObject().put("content", all))).toString())
    }
    const val ERRORS = "kino-errors.txt"

    // ---------------- «Мои устройства» ----------------

    private fun writeFile(name: String, text: String) =
        req("PATCH", "/gists/${gist()}", JSONObject().put("files", JSONObject().put(name, JSONObject().put("content", text))).toString())

    private fun devices(): JSONObject {
        val g = JSONObject(req("GET", "/gists/${findOrCreateGist()}", null))
        return Devices.read { fileText(g, it) }
    }

    /** Новое устройство: подтвердили ли на главном. @return "ok" / "wait" / "badcode" / "rejected" */
    @Synchronized fun pendingCheck(): String {
        val o = devices()
        val (st, txt) = Devices.check(o)
        if (txt != null) writeFile(Devices.FILE, txt)
        when (st) {
            "ok" -> prefs().edit().remove("error").apply()
            "rejected" -> signOut()
        }
        return st
    }

    /** Список устройств из облака (свежий). */
    @Synchronized fun refreshDevices(): List<Devices.Dev> {
        val o = devices()
        val (txt, _) = if (Vault.has(app)) Devices.touch(o) else (null to false)
        if (txt != null) writeFile(Devices.FILE, txt)
        return Devices.cached()
    }

    /** Главное: подтвердить устройство кодом с его экрана. */
    @Synchronized fun approve(id: String, code: String) { val o = devices(); Devices.approve(o, id, code); writeFile(Devices.FILE, o.toString()) }
    /** Главное: отклонить запрос или отключить устройство (оно забудет ключ и вход на ближайшей синхронизации). */
    @Synchronized fun setRole(id: String, role: String) { val o = devices(); Devices.setRole(o, id, role); writeFile(Devices.FILE, o.toString()) }

    /** Главное выходит из аккаунта: освободить место главного (иначе новое устройство будет ждать подтверждения от него). */
    fun leaveAsMain() {
        runCatching { val o = devices(); Devices.handOverMain(o); writeFile(Devices.FILE, o.toString()) }
        // ключ забываем: при новом входе это устройство подключится как дополнительное (если главное есть) — данные остаются
        Sync.setMain(false)
        Sync.unpair()
    }

    /** Отпечаток содержимого без учёта порядка ключей. */
    private fun fingerprint(o: JSONObject): String {
        val parts = mutableListOf<String>()
        o.optJSONObject("progress")?.let { p -> p.keys().forEach { k -> p.optJSONObject(k)?.let { parts += "p|$k|" + it.optLong("u") + "|" + it.optLong("p") } } }
        o.optJSONArray("recent")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { parts += "r|" + it.optString("u") + "|" + it.optLong("t") } }
        o.optJSONArray("titles")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { parts += "t|" + it.optString("id") + "|" + it.toString().hashCode() } }
        o.optJSONArray("sites")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { parts += "s|" + it.optString("u") } }
        o.optJSONObject("sites_del")?.let { d -> d.keys().forEach { k -> parts += "sd|$k|" + d.optLong(k) } }
        o.optJSONObject("deleted")?.let { d -> d.keys().forEach { k -> parts += "d|$k|" + d.optLong(k) } }
        o.optJSONArray("marks")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { parts += "m|" + it.optString("id") + "|" + it.optLong("t") } }
        return parts.sorted().joinToString("\n").hashCode().toString()
    }

    // ---------------- облако для других приложений семейства ----------------
    // Токен и ключ не покидают Kino: Лаунчер, Пульт и др. отдают настройки сюда (через CloudProvider),
    // Kino шифрует их своим ключом и кладёт в Gist файлом <пакет>.enc.

    @Synchronized fun putApp(ctx: Context, pkg: String, plain: String) {
        if (!signedIn() || gist().isBlank()) throw IOException("облако Kino не настроено")
        val body = JSONObject().put("files", JSONObject().put("$pkg.enc", JSONObject().put("content", Vault.seal(ctx, plain))))
        req("PATCH", "/gists/${gist()}", body.toString())
    }

    fun getApp(ctx: Context, pkg: String): String? {
        if (!signedIn() || gist().isBlank()) throw IOException("облако Kino не настроено")
        val g = JSONObject(req("GET", "/gists/${gist()}", null))
        val enc = fileText(g, "$pkg.enc") ?: return null
        return Vault.open(ctx, enc) ?: throw IOException("другой ключ шифрования")
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("Authorization", "Bearer ${token()}")
        c.setRequestProperty("User-Agent", "Kino")
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.also { c.disconnect() }
    }

    private fun req(method: String, path: String, body: String?, tok: String = token()): String {
        val c = URL(API + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 10000; c.readTimeout = 20000
        c.setRequestProperty("Authorization", "Bearer $tok")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        c.setRequestProperty("User-Agent", "Kino")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        c.disconnect()
        if (code !in 200..299) throw IOException("GitHub $code: " + runCatching { JSONObject(text).optString("message") }.getOrDefault(text.take(120)))
        return text
    }
}
