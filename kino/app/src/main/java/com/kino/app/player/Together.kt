package com.kino.app.player

import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * «Смотреть вместе» в одной сети Wi‑Fi: ведущий раз в секунду рассылает, что и где играет,
 * остальные подстраиваются (то же видео, та же секунда, общая пауза). Пауза и перемотка у любого — у всех.
 *  WT1 json{name,title,uri,page,pos,playing}  ведущий → все (широковещательно)
 *  WTC json{cmd: play|pause|seek, pos}        участник → ведущему
 */
object Together {
    const val PORT = 47840
    private val main = Handler(Looper.getMainLooper())

    class Host(val ip: InetAddress, val name: String, val title: String)

    @Volatile private var sock: DatagramSocket? = null
    @Volatile var role = ""; private set   // "", "host", "guest"
    @Volatile private var hostIp: InetAddress? = null
    /** гости, которых знаем по адресу: им шлём напрямую (широковещание режут некоторые роутеры) */
    private val peers = java.util.concurrent.CopyOnWriteArraySet<InetAddress>()

    fun addPeer(ip: InetAddress) { peers += ip }

    private fun open(): DatagramSocket = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; soTimeout = 1000; bind(InetSocketAddress(PORT)) }

    fun stop() {
        role = ""; hostIp = null; peers.clear()
        runCatching { sock?.close() }; sock = null
    }

    /** Ведущий. state() — текущее состояние (вызывается из фонового потока), onCmd — команда участника (в главном потоке). */
    fun host(state: () -> JSONObject?, onCmd: (String, Long) -> Unit) {
        stop()
        val s = runCatching { open() }.getOrNull() ?: return
        sock = s; role = "host"
        Thread {
            val bcast = InetAddress.getByName("255.255.255.255")
            var next = 0L
            val buf = ByteArray(2048)
            while (sock === s) {
                if (System.currentTimeMillis() >= next) {
                    next = System.currentTimeMillis() + 1000
                    state()?.let { o ->
                        val b = ("WT1" + o.put("name", Build.MODEL).put("t", System.currentTimeMillis()).toString()).toByteArray()
                        runCatching { s.send(DatagramPacket(b, b.size, bcast, PORT)) }
                        for (ip in peers) runCatching { s.send(DatagramPacket(b, b.size, ip, PORT)) }
                    }
                }
                val p = DatagramPacket(buf, buf.size)
                try { s.soTimeout = 250; s.receive(p) } catch (e: SocketTimeoutException) { continue } catch (e: Throwable) { break }
                val t = String(buf, 0, p.length)
                if (!t.startsWith("WTC")) continue
                runCatching { JSONObject(t.substring(3)) }.getOrNull()?.let { o ->
                    peers += p.address
                    if (o.optString("cmd") != "join") main.post { onCmd(o.optString("cmd"), o.optLong("pos", -1)) }
                    next = 0  // сразу разослать новое состояние
                }
            }
        }.start()
    }

    /** Найти ведущих в сети (за ~2 с). */
    fun discover(done: (List<Host>) -> Unit) = Thread {
        val found = LinkedHashMap<String, Host>()
        runCatching {
            open().use { s ->
                val end = System.currentTimeMillis() + 2500
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (e: SocketTimeoutException) { continue }
                    val t = String(buf, 0, p.length)
                    if (!t.startsWith("WT1")) continue
                    val o = runCatching { JSONObject(t.substring(3)) }.getOrNull() ?: continue
                    found[p.address.hostAddress ?: continue] = Host(p.address, o.optString("name"), o.optString("title"))
                }
            }
        }
        main.post { done(found.values.toList()) }
    }.start()

    /** Участник: состояние ведущего приходит в главный поток. */
    fun guest(ip: InetAddress, onState: (JSONObject) -> Unit) {
        stop()
        val s = runCatching { open() }.getOrNull() ?: return
        sock = s; role = "guest"; hostIp = ip
        // «я здесь» ведущему — он будет слать нам напрямую
        Thread {
            while (sock === s) {
                val b = ("WTC" + JSONObject().put("cmd", "join")).toByteArray()
                runCatching { s.send(DatagramPacket(b, b.size, ip, PORT)) }
                Thread.sleep(3000)
            }
        }.start()
        Thread {
            val buf = ByteArray(2048)
            while (sock === s) {
                val p = DatagramPacket(buf, buf.size)
                try { s.receive(p) } catch (e: SocketTimeoutException) { continue } catch (e: Throwable) { break }
                if (p.address != ip) continue
                val t = String(buf, 0, p.length)
                if (!t.startsWith("WT1")) continue
                runCatching { JSONObject(t.substring(3)) }.getOrNull()?.let { o -> main.post { if (sock === s) onState(o) } }
            }
        }.start()
    }

    /** Участник просит ведущего: play, pause, seek. */
    fun send(cmd: String, pos: Long) {
        val s = sock ?: return; val ip = hostIp ?: return
        Thread {
            val b = ("WTC" + JSONObject().put("cmd", cmd).put("pos", pos)).toByteArray()
            runCatching { s.send(DatagramPacket(b, b.size, ip, PORT)) }
        }.start()
    }
}
