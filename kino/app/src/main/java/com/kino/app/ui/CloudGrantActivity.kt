package com.kino.app.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.data.Cloud
import com.kino.app.data.Vault

/**
 * Общий аккаунт для всех приложений семейства: Лаунчер, Пульт, Передача, Спектр просят у Kino доступ к облаку.
 * Токен и ключ шифрования им НЕ отдаются: после «Разрешить» они сохраняют настройки через Kino (CloudProvider).
 */
class CloudGrantActivity : AppCompatActivity() {
    private val family = mapOf(
        "com.example.tvlauncher" to "Лаунчер", "com.example.pult" to "Пульт",
        "com.example.peredacha" to "Передача", "com.example.spectrum" to "Спектр"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val caller = callingPackage
        val name = family[caller]
        when {
            name == null -> { setResult(RESULT_CANCELED); finish() }
            !Cloud.signedIn() || !Vault.has(this) -> {
                MaterialAlertDialogBuilder(this).setTitle("Облако не настроено")
                    .setMessage("Сначала включите синхронизацию в Kino: «Ещё» → «Синхронизация» (вход через GitHub или подключение к главному устройству).")
                    .setPositiveButton("ОК") { _, _ -> setResult(RESULT_CANCELED); finish() }
                    .setOnCancelListener { setResult(RESULT_CANCELED); finish() }.show()
            }
            else -> MaterialAlertDialogBuilder(this).setTitle("Доступ к облаку")
                .setMessage("«$name» просит сохранять свои настройки в вашем облаке через Kino. Доступ к аккаунту GitHub и ключу шифрования он не получит.")
                .setNegativeButton("Запретить") { _, _ -> setResult(RESULT_CANCELED); finish() }
                .setPositiveButton("Разрешить") { _, _ ->
                    com.kino.app.data.CloudProvider.grant(this, caller!!)
                    setResult(RESULT_OK, Intent().putExtra("user", Cloud.user()))
                    finish()
                }
                .setOnCancelListener { setResult(RESULT_CANCELED); finish() }.show()
        }
    }
}
