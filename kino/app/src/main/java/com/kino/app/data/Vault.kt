package com.kino.app.data

import android.content.Context
import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Шифрование всего, что уходит с устройства (облако GitHub и Wi‑Fi): AES‑256‑GCM.
 * Ключ — 32 случайных байта, создаётся на главном устройстве и передаётся на другие
 * только при сопряжении по PIN-коду с экрана ТВ. Без ключа данные не прочитать — ни GitHub, ни соседям по сети.
 * Ключ хранится в отдельных настройках и никогда не попадает в облако.
 */
object Vault {
    private val rnd = SecureRandom()
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("vault", Context.MODE_PRIVATE)

    fun has(ctx: Context) = prefs(ctx).contains("key")

    private fun key(ctx: Context): ByteArray? = prefs(ctx).getString("key", null)?.let { Base64.decode(it, Base64.NO_WRAP) }

    /** Создать ключ, если его ещё нет (на главном устройстве). */
    fun ensure(ctx: Context) {
        if (has(ctx)) return
        val k = ByteArray(32).also { rnd.nextBytes(it) }
        prefs(ctx).edit().putString("key", Base64.encodeToString(k, Base64.NO_WRAP)).apply()
    }

    fun exportKey(ctx: Context): String = prefs(ctx).getString("key", "").orEmpty()
    fun importKey(ctx: Context, b64: String) = prefs(ctx).edit().putString("key", b64).apply()
    fun forget(ctx: Context) = prefs(ctx).edit().clear().apply()

    /** Короткий отпечаток ключа — сравнить, что на устройствах один и тот же. */
    fun fingerprint(ctx: Context): String {
        val k = key(ctx) ?: return "—"
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(k)
        return h.take(3).joinToString("") { "%02X".format(it) }
    }

    private fun seal(k: ByteArray, plain: String): String {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
        return Base64.encodeToString(iv + c.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun open(k: ByteArray, b64: String): String? = runCatching {
        val all = Base64.decode(b64, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, all, 0, 12))
        String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    }.getOrNull()

    fun sealWith(k: ByteArray, plain: String) = seal(k, plain)
    fun openWith(k: ByteArray, b64: String) = open(k, b64)

    fun seal(ctx: Context, plain: String): String = seal(key(ctx) ?: error("Нет ключа шифрования — выполните сопряжение"), plain)
    fun open(ctx: Context, b64: String): String? = key(ctx)?.let { open(it, b64) }

    // ---------- сопряжение по PIN ----------

    private fun pinKey(pin: String, salt: String): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), ("kino-pair:" + salt).toByteArray(), 150_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
    }

    fun sealPin(pin: String, salt: String, plain: String) = seal(pinKey(pin, salt), plain)
    fun openPin(pin: String, salt: String, b64: String) = open(pinKey(pin, salt), b64)

    // ---------- восстановление через GitHub: ключ, зашифрованный паролем восстановления ----------

    private fun passKey(pass: String, salt: String, iter: Int): ByteArray {
        val spec = PBEKeySpec(pass.toCharArray(), ("kino-recovery:" + salt).toByteArray(), iter, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
    }

    /** Ключ этого устройства под паролем (для файла в Gist). Пароль нигде не хранится. */
    fun sealRecovery(ctx: Context, pass: String): String {
        val salt = randomId(16); val iter = 200_000
        return org.json.JSONObject().put("v", 1).put("salt", salt).put("iter", iter)
            .put("box", seal(passKey(pass, salt, iter), exportKey(ctx).ifBlank { error("Нет ключа") })).toString()
    }

    /** Ключ из файла восстановления или null — неверный пароль. */
    fun openRecovery(json: String, pass: String): String? = runCatching {
        val o = org.json.JSONObject(json)
        open(passKey(pass, o.getString("salt"), o.optInt("iter", 200_000)), o.getString("box"))
    }.getOrNull()

    fun newPin(): String = (100000 + rnd.nextInt(900000)).toString()
    fun randomId(bytes: Int = 16): String = ByteArray(bytes).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
}
