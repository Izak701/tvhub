package com.example.peredacha

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Открытое соединение: по Wi-Fi это TCP, по Bluetooth — RFCOMM. Протокол одинаковый. */
class Conn(val inp: InputStream, val out: OutputStream, private val closer: () -> Unit) {
    fun close() {
        try {
            closer()
        } catch (e: Throwable) {
        }
    }
}

/** Куда отправлять. */
abstract class Target(val label: String) {
    abstract fun open(): Conn
}

interface TransferUi {
    /** Спросить пользователя, принять ли. Вызывается не из главного потока и ждёт ответа. */
    fun ask(from: String, name: String, size: Long, isText: Boolean): Boolean
    fun progress(label: String, done: Long, total: Long)
    fun received(name: String, size: Long, uri: String, where: String)
    fun receivedText(text: String, from: String)
    fun error(msg: String)
    /** Докачка уже принятого файла: без повторного вопроса. */
    fun resumed(from: String, name: String, size: Long, offset: Long) {}
}

/** Получатель отказал — повторять бессмысленно. */
class RefusedException(msg: String) : IOException(msg)

class Sink(val out: OutputStream, val uri: String, val finish: () -> String, val abort: () -> Unit) {
    /** Сколько байт уже лежит в файле (для докачки). */
    var offset = 0L
    /** Оставить недокачанный файл, чтобы продолжить позже. */
    var keep: () -> Unit = {}
}

object Storage {
    fun safeName(raw: String): String {
        var n = raw.replace('/', '_').replace('\\', '_').replace(Regex("[\\u0000-\\u001f]"), "").trim()
        if (n.isEmpty() || n == "." || n == "..") n = "file"
        if (n.length > 120) n = n.take(120)
        return n
    }

    private const val PART_MIN = 1L shl 20 // докачка для файлов от 1 МБ
    private const val PART_TTL = 6L * 24 * 3600 * 1000 // недокачки старше 6 дней забываем

    private fun parts(ctx: Context) = ctx.getSharedPreferences("partials", Context.MODE_PRIVATE)
    private fun partKey(name: String, size: Long) = "$name|$size"

    private fun forget(ctx: Context, key: String) = parts(ctx).edit().remove(key).apply()

    private fun remember(ctx: Context, key: String, where: String) =
        parts(ctx).edit().putString(key, System.currentTimeMillis().toString() + "|" + where).apply()

    /** Есть ли недокачанная часть этого файла и сколько в ней байт. */
    fun partial(ctx: Context, name: String, size: Long): Long {
        val key = partKey(name, size)
        val v = parts(ctx).getString(key, null) ?: return 0
        val t = v.substringBefore('|').toLongOrNull() ?: 0
        val where = v.substringAfter('|')
        if (System.currentTimeMillis() - t > PART_TTL) {
            forget(ctx, key); return 0
        }
        val len = try {
            if (where.startsWith("/")) File(where).let { if (it.exists()) it.length() else -1L }
            else ctx.contentResolver.openFileDescriptor(Uri.parse(where), "r")?.use { it.statSize } ?: -1L
        } catch (e: Throwable) {
            -1L
        }
        if (len <= 0 || len >= size) {
            forget(ctx, key); return 0
        }
        return len
    }

    /** Продолжить запись недокачанного файла с конца. */
    fun resume(ctx: Context, name: String, size: Long): Sink? {
        val key = partKey(name, size)
        val have = partial(ctx, name, size)
        if (have <= 0) return null
        val where = parts(ctx).getString(key, null)?.substringAfter('|') ?: return null
        return try {
            if (where.startsWith("/")) {
                val file = File(where)
                val os = FileOutputStream(file, true)
                fileSink(ctx, key, file, os).also { it.offset = have }
            } else {
                val uri = Uri.parse(where)
                val os = ctx.contentResolver.openOutputStream(uri, "wa") ?: return null
                storeSink(ctx, key, uri, os).also { it.offset = have }
            }
        } catch (e: Throwable) {
            forget(ctx, key)
            null
        }
    }

    private fun storeSink(ctx: Context, key: String, uri: Uri, os: OutputStream): Sink {
        val sink = Sink(os, uri.toString(), {
            val done = ContentValues()
            done.put(MediaStore.MediaColumns.IS_PENDING, 0)
            ctx.contentResolver.update(uri, done, null, null)
            forget(ctx, key)
            L.t("Загрузки/Peredacha")
        }, {
            try {
                os.close()
            } catch (e: Throwable) {
            }
            try {
                ctx.contentResolver.delete(uri, null, null)
            } catch (e: Throwable) {
            }
            forget(ctx, key)
        })
        sink.keep = {
            try {
                os.flush(); os.close()
            } catch (e: Throwable) {
            }
            remember(ctx, key, uri.toString())
        }
        return sink
    }

    private fun fileSink(ctx: Context, key: String, file: File, os: OutputStream): Sink {
        val sink = Sink(os, Uri.fromFile(file).toString(), { forget(ctx, key); "Download/Peredacha" }, {
            try {
                os.close()
            } catch (e: Throwable) {
            }
            file.delete()
            forget(ctx, key)
        })
        sink.keep = {
            try {
                os.flush(); os.close()
            } catch (e: Throwable) {
            }
            remember(ctx, key, file.absolutePath)
        }
        return sink
    }

    /** Новый файл; size нужен, чтобы при обрыве можно было докачать. */
    fun open(ctx: Context, name: String, size: Long = -1): Sink {
        val key = partKey(name, size)
        val sink = openNew(ctx, name, key)
        if (size < PART_MIN) sink.keep = { sink.abort() }
        return sink
    }

    private fun openNew(ctx: Context, name: String, key: String): Sink {
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues()
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime)
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Peredacha")
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1)
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw IOException(L.t("Не удалось создать файл"))
            val os = ctx.contentResolver.openOutputStream(uri) ?: throw IOException(L.t("Не удалось открыть файл"))
            return storeSink(ctx, key, uri, os)
        }
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Peredacha")
        dir.mkdirs()
        var f = File(dir, name)
        var k = 1
        val base = name.substringBeforeLast('.', name)
        val dot = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        while (f.exists()) {
            f = File(dir, "${base} (${k})${dot}")
            k++
        }
        val file = f
        val os = FileOutputStream(file)
        return fileSink(ctx, key, file, os)
    }

    /** Имя и размер выбранного файла. */
    fun meta(ctx: Context, uri: Uri): Pair<String, Long> {
        var name = "file"
        var size = -1L
        try {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) name = c.getString(ni) ?: name
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (e: Throwable) {
        }
        if (size < 0) {
            try {
                ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { if (it.length >= 0) size = it.length }
            } catch (e: Throwable) {
            }
        }
        return safeName(name) to size
    }
}

/**
 * Протокол: "FSND1", тип (0 файл, 1 текст), имя, размер.
 * Получатель отвечает 1 (принять) или 0 (отказ), затем идут данные, затем 1 — «сохранено».
 * Докачка: отправитель ставит в типе флаг 0x20. Новый получатель, если у него есть начало
 * файла, отвечает 2 + long смещение, и данные идут с этого места. Старый получатель флаг
 * не знает и просто отвечает 1 — всё работает как раньше.
 */
object Proto {
    private const val MAGIC = "FSND1"
    private const val BUF = 256 * 1024
    const val F_RESUME = 0x20

    fun fmt(b: Long): String {
        if (b < 1024) return L.f("{} Б", b)
        if (b < 1024 * 1024) return String.format(L.t("%.1f КБ"), b / 1024.0)
        if (b < 1024L * 1024 * 1024) return String.format(L.t("%.1f МБ"), b / 1048576.0)
        return String.format(L.t("%.2f ГБ"), b / 1073741824.0)
    }

    /** Ускоряем TCP: большие буферы, без задержек на мелких пакетах. */
    fun tune(s: Socket) {
        try {
            s.tcpNoDelay = true
            s.sendBufferSize = 1 shl 20
            s.receiveBufferSize = 1 shl 20
        } catch (e: Throwable) {
        }
    }

    /** Есть ли по адресу наше приложение с включённым приёмом. Возвращает имя устройства. */
    fun probe(host: String, port: Int): String? {
        var s: Socket? = null
        return try {
            s = Socket()
            s.connect(InetSocketAddress(host, port), 450)
            s.soTimeout = 1200
            val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            out.writeUTF(MAGIC)
            out.writeByte(9)
            out.writeUTF("probe")
            out.writeLong(0L)
            out.flush()
            val inp = DataInputStream(s.getInputStream())
            if (inp.readByte().toInt() == 7) inp.readUTF() else null
        } catch (e: Throwable) {
            null
        } finally {
            try {
                s?.close()
            } catch (e: Throwable) {
            }
        }
    }

    fun send(
        conn: Conn, type: Int, name: String, size: Long, source: InputStream,
        label: String, ui: TransferUi
    ) {
        val out = DataOutputStream(BufferedOutputStream(conn.out, BUF))
        out.writeUTF(MAGIC)
        out.writeByte(if (type == 0) type or F_RESUME else type)
        out.writeUTF(name)
        out.writeLong(size)
        out.flush()
        val r = conn.inp.read()
        if (r == 0) throw RefusedException(L.t("Получатель отказал"))
        var sent = 0L
        when (r) {
            1 -> {}
            2 -> {
                sent = DataInputStream(conn.inp).readLong()
                if (sent < 0 || sent > size) throw IOException(L.t("Нет ответа от получателя"))
                skipFully(source, sent)
            }
            else -> throw IOException(L.t("Нет ответа от получателя"))
        }
        ui.progress(label, sent, size)
        val buf = ByteArray(BUF)
        var lastUi = 0L
        while (sent < size) {
            val n = source.read(buf, 0, minOf(buf.size.toLong(), size - sent).toInt())
            if (n < 0) throw EOFException(L.t("Файл оборвался"))
            out.write(buf, 0, n)
            sent += n
            val now = System.currentTimeMillis()
            if (now - lastUi > 150) {
                lastUi = now
                ui.progress(label, sent, size)
            }
        }
        out.flush()
        ui.progress(label, size, size)
        if (conn.inp.read() != 1) throw IOException(L.t("Получатель не подтвердил"))
    }

    private fun skipFully(src: InputStream, n: Long) {
        var left = n
        val tmp = ByteArray(64 * 1024)
        while (left > 0) {
            val k = src.skip(left)
            if (k > 0) {
                left -= k
                continue
            }
            val m = src.read(tmp, 0, minOf(tmp.size.toLong(), left).toInt())
            if (m < 0) throw EOFException(L.t("Файл оборвался"))
            left -= m
        }
    }

    /**
     * Отправка с автоповтором: при обрыве связи переподключается и докачивает с места обрыва.
     * open() каждый раз открывает файл заново.
     */
    fun sendRetry(
        target: Target, name: String, size: Long, open: () -> InputStream,
        label: String, ui: TransferUi, onRetry: (Int) -> Unit = {}
    ) {
        var attempt = 0
        while (true) {
            var c: Conn? = null
            try {
                open().use { ins ->
                    c = target.open()
                    send(c!!, 0, name, size, ins, label, ui)
                }
                return
            } catch (e: RefusedException) {
                throw e
            } catch (e: IOException) {
                attempt++
                if (attempt > 4) throw e
                onRetry(attempt)
                Thread.sleep(1500L * attempt)
            } finally {
                c?.close()
            }
        }
    }

    fun receive(conn: Conn, from: String, ctx: Context, ui: TransferUi) {
        try {
            val d = DataInputStream(BufferedInputStream(conn.inp, BUF))
            if (d.readUTF() != MAGIC) return
            val raw = d.readByte().toInt()
            val canResume = (raw and F_RESUME) != 0
            val type = raw and F_RESUME.inv()
            val name = Storage.safeName(d.readUTF())
            val size = d.readLong()
            if (type == 9) {
                val o = DataOutputStream(conn.out)
                o.writeByte(7)
                o.writeUTF(Build.MODEL ?: L.t("Устройство"))
                o.flush()
                return
            }
            if (size < 0 || (type == 1 && size > 1_000_000)) return
            // Есть начало этого файла — докачиваем без повторного вопроса.
            val part = if (canResume && type == 0) Storage.resume(ctx, name, size) else null
            if (part != null) {
                ui.resumed(from, name, size, part.offset)
                val o = DataOutputStream(conn.out)
                o.writeByte(2)
                o.writeLong(part.offset)
                o.flush()
                pump(conn, d, part, name, size, ui)
                return
            }
            val ok = ui.ask(from, name, size, type == 1)
            conn.out.write(if (ok) 1 else 0)
            conn.out.flush()
            if (!ok) return
            if (type == 1) {
                val b = ByteArray(size.toInt())
                d.readFully(b)
                conn.out.write(1)
                conn.out.flush()
                ui.receivedText(String(b, Charsets.UTF_8), from)
                return
            }
            pump(conn, d, Storage.open(ctx, name, size), name, size, ui)
        } catch (e: Throwable) {
            ui.error(L.t("Приём не удался: ") + (e.message ?: e.javaClass.simpleName))
        } finally {
            conn.close()
        }
    }

    private fun pump(conn: Conn, d: DataInputStream, sink: Sink, name: String, size: Long, ui: TransferUi) {
        val label = L.f("Приём: {}", name)
        try {
            val buf = ByteArray(BUF)
            var got = sink.offset
            var lastUi = 0L
            ui.progress(label, got, size)
            while (got < size) {
                val n = d.read(buf, 0, minOf(buf.size.toLong(), size - got).toInt())
                if (n < 0) throw EOFException(L.t("Передача оборвалась"))
                sink.out.write(buf, 0, n)
                got += n
                val now = System.currentTimeMillis()
                if (now - lastUi > 150) {
                    lastUi = now
                    ui.progress(label, got, size)
                }
            }
            sink.out.flush()
            sink.out.close()
            val where = sink.finish()
            ui.progress(label, size, size)
            conn.out.write(1)
            conn.out.flush()
            ui.received(name, size, sink.uri, where)
        } catch (e: Throwable) {
            // Обрыв: начало файла сохраняем, отправитель сможет докачать.
            sink.keep()
            throw e
        }
    }
}
