package com.example.tvlauncher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/** Принимает файл от приложения «Передача» (резервная копия или плейлист) и отдаёт его лаунчеру. */
class ImportActivity : Activity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val uri: Uri? = intent.data ?: (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            if (uri != null) {
                val kind = intent.getStringExtra("kind") ?: "backup"
                val i = Intent(this, MainActivity::class.java)
                i.data = uri
                i.putExtra("import_kind", kind)
                i.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                startActivity(i)
            }
        } catch (e: Throwable) {
        }
        finish()
    }
}
