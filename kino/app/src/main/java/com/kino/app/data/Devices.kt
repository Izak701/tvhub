package com.kino.app.data

import android.content.Context
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement

/**
 * «Мои устройства»: список устройств аккаунта синхронизации — в Gist файлом devices.json (без секретов).
 *  • главное устройство одно; остальные — дополнительные;
 *  • новое устройство, вошедшее в аккаунт, где уже есть главное, ждёт подтверждения: на главном вводят код
 *    с его экрана, и ключ шифрования передаётся через облако (ECDH P‑256 + код → AES‑GCM), в открытом виде не лежит;
 *  • главное может отключить устройство: на ближайшей синхронизации оно забывает ключ и вход, данные остаются.
 */
object Devices {
    const val FILE = "devices.json"

    data class Dev(val id: String, val name: String, val model: String, val role: String, val seen: Long)

    private lateinit var app: Context
    fun init(ctx: Context) { app = ctx.applicationContext }
    private fun prefs() = app.getSharedPreferences("devices", Context.MODE_PRIVATE)

    /** Последний известный список (для экрана «Мои устройства»). */
    fun cached(): List<Dev> = parse(prefs().getString("list", null)?.let { runCatching { JSONObject(it) }.getOrNull() })

    private fun parse(o: JSONObject?): List<Dev> {
        val a = o?.optJSONArray("devices") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
            Dev(it.optString("id"), it.optString("name"), it.optString("model"), it.optString("role"), it.optLong("seen"))
        }
    }

    internal fun read(text: (String) -> String?): JSONObject =
        text(FILE)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject().put("devices", JSONArray())

    private fun find(o: JSONObject, id: String): JSONObject? {
        val a = o.optJSONArray("devices") ?: return null
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (it.optString("id") == id) return it }
        return null
    }

    private fun upsert(o: JSONObject, id: String): JSONObject =
        find(o, id) ?: JSONObject().put("id", id).also { (o.optJSONArray("devices") ?: JSONArray().also { a -> o.put("devices", a) }).put(it) }

    private fun remove(o: JSONObject, id: String) {
        val a = o.optJSONArray("devices") ?: return
        val n = JSONArray()
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (it.optString("id") != id) n.put(it) }
        o.put("devices", n)
    }

    private fun model() = listOfNotNull(Build.MANUFACTURER?.replaceFirstChar { it.uppercase() }, Build.MODEL).joinToString(" ")

    /** Есть ли в аккаунте главное устройство (не это). Старые аккаунты без списка: главное есть, если уже есть зашифрованная копия. */
    internal fun hasOtherMain(o: JSONObject, hasEncrypted: Boolean): Boolean {
        val m = o.optString("main")
        return if (m.isNotBlank()) m != Sync.id else hasEncrypted && o.optJSONArray("devices")?.length() == 0
    }

    // ---------------- при каждой синхронизации (устройство с ключом) ----------------

    /**
     * Отметиться в списке. @return новый текст devices.json (или null — без изменений) и признак «это устройство отключили».
     */
    internal fun touch(o: JSONObject): Pair<String?, Boolean> {
        val before = o.toString()
        // главное вышло из аккаунта и передало роль этому устройству (ключ у нас уже есть)
        if (o.optString("main") == Sync.id && !Sync.isMain()) Sync.setMain(true)
        // главным стало другое устройство (восстановление через GitHub) — это теперь дополнительное
        val other = o.optString("main")
        if (Sync.isMain() && other.isNotBlank() && other != Sync.id && find(o, other)?.optString("role") == "main") {
            Sync.setMain(false)
            app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("main_name", find(o, other)?.optString("name").orEmpty()).apply()
        }
        val me = find(o, Sync.id)
        if (me?.optString("role") == "removed") { remove(o, Sync.id); return o.toString() to true }
        val e = upsert(o, Sync.id)
        val main = Sync.isMain()
        if (main) o.put("main", Sync.id)
        e.put("name", Sync.name()).put("model", model()).put("role", if (main) "main" else "extra")
        val seen = e.optLong("seen")
        if (System.currentTimeMillis() - seen > 6 * 3600_000L) e.put("seen", System.currentTimeMillis())   // не переписывать файл каждую минуту
        prefs().edit().putString("list", o.toString()).apply()
        if (main) pendingFound(parse(o).filter { it.role == "pending" })
        return (if (o.toString() != before) o.toString() else null) to false
    }

    /** Главное нашло ждущие устройства — спросить код на экране. */
    var onPending: ((List<Dev>) -> Unit)? = null
    private fun pendingFound(l: List<Dev>) { if (l.isNotEmpty()) onPending?.invoke(l) }

    // ---------------- новое устройство: ждём подтверждения ----------------

    /** Встать в очередь на подключение: ключи ECDH + код для показа. @return код и новый текст devices.json */
    internal fun request(o: JSONObject): Pair<String, String> {
        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val kp = kpg.generateKeyPair()
        val code = Vault.newPin()
        prefs().edit().putString("priv", b64(kp.private.encoded)).putString("code", code).apply()
        upsert(o, Sync.id).put("name", Sync.name()).put("model", model()).put("role", "pending")
            .put("pub", b64(kp.public.encoded)).put("seen", System.currentTimeMillis()).remove("box")
        prefs().edit().putString("list", o.toString()).apply()
        return code to o.toString()
    }

    fun clear() = prefs().edit().clear().apply()

    fun waitingCode(): String? = prefs().getString("code", null)

    /**
     * Проверить, подтвердило ли главное. @return "ok", "wait", "rejected", "badcode" и новый текст devices.json (или null).
     */
    internal fun check(o: JSONObject): Pair<String, String?> {
        val me = find(o, Sync.id) ?: return "rejected" to null
        when (me.optString("role")) { "rejected", "removed" -> { remove(o, Sync.id); cancelLocal(); return "rejected" to o.toString() } }
        val box = me.optString("box").takeIf { it.isNotBlank() } ?: return "wait" to null
        val txt = runCatching { Vault.openWith(secret(me.optString("epub")), box) }.getOrNull()
        if (txt == null) {   // на главном ввели не тот код — ждём новой попытки
            me.remove("box"); me.remove("epub"); me.put("role", "pending")
            return "badcode" to o.toString()
        }
        val j = JSONObject(txt)
        Vault.importKey(app, j.getString("key"))
        Sync.setMain(false)
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("main_name", j.optString("from")).apply()
        me.remove("box"); me.remove("epub"); me.remove("pub"); me.put("role", "extra")
        cancelLocal()
        prefs().edit().putString("list", o.toString()).apply()
        return "ok" to o.toString()
    }

    /** Это устройство — новое главное: остальных отключить (подключатся заново кодом), запрос на подключение снять. */
    internal fun takeOver(o: JSONObject): String {
        val a = o.optJSONArray("devices") ?: JSONArray().also { o.put("devices", it) }
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (it.optString("id") != Sync.id) it.put("role", "removed") }
        val me = upsert(o, Sync.id).put("name", Sync.name()).put("model", model()).put("role", "main").put("seen", System.currentTimeMillis())
        me.remove("pub"); me.remove("box"); me.remove("epub")
        o.put("main", Sync.id)
        cancelLocal()
        prefs().edit().putString("list", o.toString()).apply()
        return o.toString()
    }

    /** Восстановление паролем: это устройство — главное; прежнее главное (с тем же ключом) станет дополнительным. */
    internal fun recoverAsMain(o: JSONObject): String {
        val old = o.optString("main")
        if (old.isNotBlank() && old != Sync.id) find(o, old)?.put("role", "extra")
        val me = upsert(o, Sync.id).put("name", Sync.name()).put("model", model()).put("role", "main").put("seen", System.currentTimeMillis())
        me.remove("pub"); me.remove("box"); me.remove("epub")
        o.put("main", Sync.id)
        cancelLocal()
        prefs().edit().putString("list", o.toString()).apply()
        return o.toString()
    }

    private fun cancelLocal() = prefs().edit().remove("priv").remove("code").apply()

    private fun secret(epubB64: String): ByteArray {
        val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(unb64(prefs().getString("priv", "")!!)))
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unb64(epubB64)))
        val ka = KeyAgreement.getInstance("ECDH").apply { init(priv); doPhase(pub, true) }
        return derive(ka.generateSecret(), prefs().getString("code", "")!!)
    }

    // ---------------- главное устройство: подтвердить / отклонить / отключить ----------------

    /** Подтвердить устройство кодом с его экрана: ключ шифрования уходит зашифрованным для него. */
    internal fun approve(o: JSONObject, id: String, code: String) {
        val e = find(o, id) ?: error("Устройство уже не ждёт подключения")
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unb64(e.optString("pub"))))
        val eph = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val ka = KeyAgreement.getInstance("ECDH").apply { init(eph.private); doPhase(pub, true) }
        val k = derive(ka.generateSecret(), code.trim())
        val box = Vault.sealWith(k, JSONObject().put("key", Vault.exportKey(app)).put("from", Sync.name()).toString())
        e.put("box", box).put("epub", b64(eph.public.encoded)).put("role", "approving")
    }

    internal fun setRole(o: JSONObject, id: String, role: String) { find(o, id)?.put("role", role) }

    /** Главное уходит из аккаунта: роль главного — самому недавнему дополнительному (у него есть ключ), себя убрать. */
    internal fun handOverMain(o: JSONObject) {
        remove(o, Sync.id)
        val next = parse(o).filter { it.role == "extra" }.maxByOrNull { it.seen }
        if (next != null) { o.put("main", next.id); find(o, next.id)?.put("role", "main") } else o.remove("main")
    }

    private fun derive(secret: ByteArray, code: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(secret + ("kino-devices:" + code).toByteArray())

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
}
