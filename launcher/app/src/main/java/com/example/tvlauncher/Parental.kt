package com.example.tvlauncher

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import java.security.MessageDigest

/** Детский замок: выбранные приложения открываются только по PIN (после ввода — 10 минут без вопросов). */
object Parental {
    private fun p(ctx: Context) = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    private var openUntil = 0L

    private fun hash(pin: String) = MessageDigest.getInstance("SHA-256").digest(("tvl:" + pin).toByteArray())
        .joinToString("") { "%02x".format(it) }

    fun hasPin(ctx: Context) = p(ctx).getString("par_pin", "").orEmpty().isNotBlank()
    fun locked(ctx: Context): Set<String> = p(ctx).getStringSet("par_apps", emptySet()) ?: emptySet()
    fun setLocked(ctx: Context, s: Set<String>) = p(ctx).edit().putStringSet("par_apps", s).apply()
    fun label(ctx: Context) = if (!hasPin(ctx)) L.t("выключен") else L.f("закрыто приложений: {}", locked(ctx).size)

    /** Нужен ли PIN для приложения, которое сейчас открылось (для службы спец. возможностей). */
    fun needsPin(c: Context, pkg: String) = hasPin(c) && pkg in locked(c) && SystemClock.elapsedRealtime() >= openUntil

    /** Проверить PIN без окна (окно — в ParentalLockActivity). */
    fun check(c: Context, pin: String): Boolean {
        val ok = hash(pin) == p(c).getString("par_pin", "")
        if (ok) openUntil = SystemClock.elapsedRealtime() + 10 * 60_000L
        return ok
    }

    /** true — можно открывать сразу. false — спросили PIN, при верном вызовется onOk. */
    fun allow(a: Activity, pkg: String, onOk: () -> Unit): Boolean {
        if (!hasPin(a) || pkg !in locked(a) || SystemClock.elapsedRealtime() < openUntil) return true
        ask(a, L.t("Детский замок: введите PIN")) { onOk() }
        return false
    }

    /** Спросить PIN (для входа в настройки замка тоже). */
    fun ask(a: Activity, title: String, onOk: () -> Unit) {
        if (!hasPin(a)) { onOk(); return }
        UiDialogs.input(a, title, "", secret = true) { t ->
            if (hash(t) == p(a).getString("par_pin", "")) {
                openUntil = SystemClock.elapsedRealtime() + 10 * 60_000L
                onOk()
            } else Toast.makeText(a, L.t("Неверный PIN"), Toast.LENGTH_SHORT).show()
        }
    }

    fun setPin(a: Activity, done: () -> Unit) {
        UiDialogs.input(a, L.t("Новый PIN (4–8 цифр, пусто — выключить)"), "", secret = true, allowEmpty = true) { t ->
            if (t.isEmpty()) { p(a).edit().remove("par_pin").apply(); Toast.makeText(a, L.t("Замок выключен"), Toast.LENGTH_SHORT).show(); done(); return@input }
            if (t.length !in 4..8 || !t.all { it.isDigit() }) { Toast.makeText(a, L.t("Нужно 4–8 цифр"), Toast.LENGTH_SHORT).show(); return@input }
            p(a).edit().putString("par_pin", hash(t)).apply()
            Toast.makeText(a, L.t("PIN сохранён"), Toast.LENGTH_SHORT).show()
            done()
        }
    }
}
