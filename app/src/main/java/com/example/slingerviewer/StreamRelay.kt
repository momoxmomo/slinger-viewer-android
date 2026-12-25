package com.example.slingerviewer

import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

/**
 * Slingerの映像を、区切りをそろえてからlibVLCへ渡す、アプリ内の中継。
 *
 * Slingerは配信の始めに、ASFのヘッダーのあとへ半端なデータ(前のパケットの切れ端)を混ぜて送る。
 * libVLCはそれを壊れたパケットとして読み、内容によっては「配信が終わった」と判断して再生をやめてしまう。
 * ここで半端なデータを捨て、正しいパケットだけを流す。1回の再生につき1つ作り、使い終わったら close する。
 */
class StreamRelay(private val url: String) {

    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    @Volatile private var client: Socket? = null
    @Volatile private var conn: HttpURLConnection? = null
    @Volatile private var closed = false

    /** サーバーから受け取った量(受信が止まったかの判断用) */
    @Volatile var received = 0L
        private set

    val localUrl = "http://127.0.0.1:${server.localPort}/stream"

    init {
        Thread({ run() }, "StreamRelay").start()
    }

    /** 待たずに閉じる。サーバーとの接続もすぐ切る(Slingboxは同時に1本しかつなげないため) */
    fun close() {
        closed = true
        Thread { closeAll() }.start()
    }

    private fun closeAll() {
        try { server.close() } catch (_: Exception) {}
        try { client?.close() } catch (_: Exception) {}
        try { conn?.disconnect() } catch (_: Exception) {}
    }

    private fun run() {
        try {
            val s = server.accept()
            client = s
            server.close()
            skipRequest(s.getInputStream())
            val out = s.getOutputStream()
            val c = URL(url).openConnection() as HttpURLConnection
            conn = c
            c.connectTimeout = 10_000
            c.setRequestProperty("Accept-Encoding", "identity")
            if (closed) return
            if (c.responseCode != 200) {
                out.write("HTTP/1.0 503 Service Unavailable\r\n\r\n".toByteArray())
                return
            }
            out.write("HTTP/1.0 200 OK\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray())
            relay(Counting(c.inputStream), out)
        } catch (_: Exception) {
            // 切断や停止。libVLC側には「配信の終わり」として伝わる
        } finally {
            closeAll()
        }
    }

    private fun skipRequest(input: InputStream) {
        var last4 = 0
        while (last4 != 0x0D0A0D0A) {
            val b = input.read()
            if (b < 0) return
            last4 = (last4 shl 8) or b
        }
    }

    private inner class Counting(private val src: InputStream) : InputStream() {
        override fun read(): Int = src.read().also { if (it >= 0) received++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            src.read(b, off, len).also { if (it > 0) received += it }
    }

    companion object {
        private val HEADER_GUID = bytes(0x30, 0x26, 0xB2, 0x75)
        private val FILE_PROPERTIES_GUID = bytes(
            0xA1, 0xDC, 0xAB, 0x8C, 0x47, 0xA9, 0xCF, 0x11, 0x8E, 0xE4, 0x00, 0xC0, 0x0C, 0x20, 0x53, 0x65)
        /** ASFのパケットの始まり */
        private val PACKET_START = bytes(0x82, 0x00, 0x00)

        private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

        private fun ByteArray.startsAt(pos: Int, mark: ByteArray): Boolean =
            pos + mark.size <= size && mark.indices.all { this[pos + it] == mark[it] }

        private fun ByteArray.le(pos: Int, n: Int): Long =
            (0 until n).fold(0L) { v, i -> v or ((this[pos + i].toLong() and 0xff) shl (8 * i)) }

        /** ちょうど n バイト読む。途中で終わったら読めた分だけ返す */
        private fun InputStream.take(n: Int): ByteArray {
            val b = ByteArray(n)
            var got = 0
            while (got < n) {
                val r = read(b, got, n - got)
                if (r < 0) return b.copyOf(got)
                got += r
            }
            return b
        }

        /** ヘッダーをそのまま流し、続くパケットは区切りをそろえて流す。ASFでなければ何も変えない */
        fun relay(input: InputStream, out: OutputStream) {
            val first = input.take(24)
            out.write(first)
            val headerSize = if (first.size == 24 && first.startsAt(0, HEADER_GUID)) first.le(16, 8) else 0L
            if (headerSize !in 30L..65_536L) { input.copyTo(out); return }
            val rest = input.take(headerSize.toInt() - 24 + 50)   // 50 = データ部の見出し
            out.write(rest)
            out.flush()
            val at = rest.indices.firstOrNull { rest.startsAt(it, FILE_PROPERTIES_GUID) }
            val size = if (at != null && at + 100 <= rest.size) rest.le(at + 96, 4) else 0L
            if (size !in 64L..65_536L) { input.copyTo(out); return }
            packets(input, out, size.toInt())
        }

        private fun packets(source: InputStream, out: OutputStream, size: Int) {
            val input = PushbackInputStream(source, size * 2 + PACKET_START.size)
            while (true) {
                val packet = input.take(size)
                if (packet.size < size) return
                if (packet.startsAt(0, PACKET_START)) {
                    out.write(packet)
                    out.flush()
                    continue
                }
                // ずれている: 次のパケットの分まで読み、始まりの印が size おきに並ぶ所を探して、そこから読み直す
                val more = packet + input.take(size + PACKET_START.size)
                if (more.size < size * 2 + PACKET_START.size) return
                val start = (1..size).firstOrNull {
                    more.startsAt(it, PACKET_START) && more.startsAt(it + size, PACKET_START)
                } ?: size
                input.unread(more, start, more.size - start)
            }
        }
    }
}
