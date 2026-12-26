package com.example.slingerviewer

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * ソニーのレコーダー(BDZ)と家のLANで直接やりとりする。予約、録画の一覧、再生、選局、リモコンのキー。
 * Video & TV SideView と同じ窓口(UPnP の X_ScheduledRecording / X_PvrControl)を使う。
 * 形式は公開プロジェクト hiroaki0923/bdzbridge(MIT)の文書と、BDZ-EW510 での確認による。
 * どれもネットワーク処理なので、メインスレッドでは呼ばない。失敗したら例外(文はそのまま画面に出せる)。
 */
class Recorder(private val prefs: ServerPrefs, private val waking: () -> Unit = {}) {

    open class Failure(val code: Int, message: String) : Exception(message)

    /** 受け口を閉じて眠っている(操作はまだ届いていないので、送り直してよい) */
    private class Asleep(message: String) : Failure(0, message)

    /** 予約。repeat と mode は REPEATS / MODES の値 */
    data class Reservation(
        val id: String, val title: String, val start: Long, val seconds: Int,
        val type: Int, val service: Int, val matching: String,
        val mode: String, val repeat: String, val dest: String,
        val auto: Boolean, val conflict: Boolean, val recording: Boolean
    )

    /** 録画した番組 */
    data class Recording(
        val id: String, val title: String, val start: Long, val seconds: Int,
        val type: Int, val service: Int, val sizeMb: Int, val dest: String, val genre: Int,
        val protected: Boolean, val unwatched: Boolean, val recording: Boolean
    )

    class Disk(val name: String, val freeMb: Long, val totalMb: Long)

    // ---------------------------------------------------------------- 予約
    fun reservations(): List<Reservation> = items(SCHEDULE, "X_GetRecordScheduleList", "").map { (id, x) ->
        val (type, service) = channel(x)
        Reservation(id, text(x, "title"), time(x), number(x, "scheduledDuration"), type, service,
            text(x, "desiredMatchingID"), text(x, "desiredQualityMode"), text(x, "scheduledConditionID"),
            text(x, "recordDestinationID"), text(x, "reservationCreatorID") == "1100",
            text(x, "conflictID").let { it.isNotEmpty() && it != "0" }, text(x, "recordingFlag") == "1")
    }.sortedBy { it.start }

    /** 予約する(r.id が空なら新しく作る。入っていれば、その予約を変える) */
    fun save(r: Reservation) {
        val change = r.id.isNotEmpty()
        call(SCHEDULE, if (change) "X_UpdateRecordSchedule" else "X_CreateRecordSchedule", "Elements" to elements(r))
    }

    /** 消す直前に一覧を読み直す。おまかせ予約の番号は、レコーダーが付け直すことがあるため */
    fun cancel(r: Reservation) {
        val now = reservations().firstOrNull { it.type == r.type && it.service == r.service && it.start == r.start }
            ?: throw Failure(804, "この予約はもうありません")
        call(SCHEDULE, "X_DeleteRecordSchedule", "RecordScheduleID" to now.id)
    }

    // ---------------------------------------------------------------- 録画した番組
    /** 新しい順 */
    fun recordings(dest: String): List<Recording> =
        items(SCHEDULE, "X_GetTitleList", if (dest == HDD) "" else "recordDestinationID=\"$dest\"").map { (id, x) ->
            val (type, service) = channel(x)
            Recording(id, text(x, "title"), time(x), number(x, "scheduledDuration"), type, service,
                number(x, "recordSize"), dest, number(x, "genreID") / 16, text(x, "titleProtectFlag") == "1", text(x, "titleNewFlag") == "1",
                text(x, "recordingFlag") == "1")
        }.sortedByDescending { it.start }

    fun delete(t: Recording) { call(SCHEDULE, "X_DeleteTitle", "TitleID" to t.id) }

    fun protect(t: Recording, on: Boolean) = updateTitle(t, "<titleProtectFlag>${if (on) 1 else 0}</titleProtectFlag>")

    fun rename(t: Recording, title: String) = updateTitle(t, "<title>${escape(title)}</title>")

    private fun updateTitle(t: Recording, change: String) {
        call(SCHEDULE, "X_UpdateTitle", "Elements" to "$XSRS<item id=\"${t.id}\">$change</item></xsrs>")
    }

    /** 番組の説明 */
    fun detail(t: Recording): String {
        val x = call(CONTROL, "X_GetTitleDetail", "Id" to t.id)
        return Regex("(?s)<(summary|detail\\d*)>(.*?)</\\1>").findAll(x)
            .map { unescape(it.groupValues[2]).trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    /** レコーダーで再生を始める(映像はSlingboxから見える)。電源が切れていれば入れる */
    fun play(t: Recording) {
        powerOn()
        call(CONTROL, "X_PlayControlTitle", "TitleID" to t.id, "Operation" to "play", "Position" to "")
    }

    fun disk(dest: String): Disk? {
        val x = call(CONTROL, "X_GetMediaInfo", "recordDestinationID" to dest)
        if (text(x, "mount") != "1") return null
        return Disk(text(x, "name"), text(x, "remain").toLongOrNull() ?: 0, text(x, "total").toLongOrNull() ?: 0)
    }

    // ---------------------------------------------------------------- 操作
    fun isOn(): Boolean = (text(call(CONTROL, "X_GetPlayStatus"), "powerstatus") == "PowerOn")
        .also { onAt = if (it) System.nanoTime() else null }

    /** オンと確かめた時刻 */
    @Volatile private var onAt: Long? = null

    /** 10秒以内にオンと確かめていれば、調べ直さない(キーの続け押しを速くする) */
    fun surelyOn(): Boolean = onAt?.let { System.nanoTime() - it < 10_000_000_000L } == true || isOn()

    /** 電源が切れていれば入れて、入るまで待つ */
    fun powerOn() {
        if (isOn()) return
        call(CONTROL, "X_PowerControl", "Operation" to "on")
        repeat(20) {
            Thread.sleep(1000)
            if (isOn()) { Thread.sleep(2000); return }
        }
        throw Failure(0, "レコーダーの電源が入りませんでした")
    }

    fun press(name: String) { call(CONTROL, "X_InputRemoteKey", "RemoteKey" to name) }

    /** いま録画しているか(予約と、手で始めた録画の両方を調べる) */
    fun isRecording(): Boolean = reservations().any { it.recording } ||
        listOf(HDD, USB).any { d -> recordings(d).any { it.recording } }

    /** 電源を切る(待機にする) */
    fun powerOff() {
        onAt = null
        press("POWER")
    }

    /** 番号を打たずに直接選局する。本当に切り替わったら true */
    fun tune(type: Int, service: Int): Boolean {
        call(CONTROL, "X_ChangeLiveCh", "BroadcastType" to type.toString(), "ServiceID" to service.toString())
        repeat(8) {
            if (channel(call(CONTROL, "X_GetWatchingChInfo")) == (type to service)) return true
            Thread.sleep(400)
        }
        return false
    }

    /** 接続テスト。機種の名前を返す */
    fun check(): String {
        val x = http("/description.xml", null, "")
        call(CONTROL, "X_GetPlayStatus")
        return text(x, "friendlyName")
    }

    // ---------------------------------------------------------------- 通信
    private fun items(service: Service, action: String, search: String): List<Pair<String, String>> {
        val x = call(service, action, "SearchCriteria" to search, "Filter" to "", "StartingIndex" to "0",
            "RequestedCount" to "0", "SortCriteria" to "")
        return ITEM.findAll(x).map { it.groupValues[1] to it.groupValues[2] }.toList()
    }

    /** 答えの中身(Result の XML)を返す */
    private fun call(service: Service, action: String, vararg args: Pair<String, String>): String {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:$action xmlns:u=\"${service.type}\">" +
            args.joinToString("") { (k, v) -> "<$k>${escape(v)}</$k>" } + "</u:$action></s:Body></s:Envelope>"
        return unescape(http(service.path, body, "\"${service.type}#$action\"").substringAfter("<Result>", "").substringBefore("</Result>"))
    }

    /** 電源を切ってしばらくたつと、レコーダーは受け口を閉じて眠る。そのときは起こしてから送り直す */
    private fun http(path: String, body: String?, action: String): String {
        val answer = try { request(path, body, action) } catch (e: Asleep) {
            val mac = prefs.recorderMac
            if (mac.isEmpty()) throw e
            waking()
            val host = prefs.recorderHost
            if (!wake(host.substringBefore(':'), host.substringAfter(':', "").toIntOrNull() ?: PORT, mac))
                throw Failure(0, "レコーダーを起こせませんでした。本体かリモコンで電源を入れてください")
            request(path, body, action)
        }
        if (!learned) {
            learned = true
            try { learnMac() } catch (_: Failure) {}
        }
        return answer
    }

    @Volatile private var learned = false

    /** 起こす合図に使うMAC(有線と無線)を覚えておく */
    private fun learnMac() {
        val x = call(CONTROL, "X_GetPrivateIp")
        val macs = listOf("macAddress", "wirelessMacAddress").map { text(x, it) }
            .filter { MAC.matches(it) && it != "00:00:00:00:00:00" }.joinToString(",")
        if (macs.isNotEmpty() && macs != prefs.recorderMac) prefs.recorderMac = macs
    }

    private fun request(path: String, body: String?, action: String): String {
        if (prefs.recorderHost.isBlank()) throw Failure(0, "レコーダーのIPが未設定です(サーバー設定)")
        val host = prefs.recorderHost.substringBefore(':')
        val port = prefs.recorderHost.substringAfter(':', "").toIntOrNull() ?: PORT
        try {
            val c = URL("http://$host:$port$path").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 5_000
                c.readTimeout = 20_000
                c.setRequestProperty("X-AV-Client-Info", "av=5.0; mn=\"SlingerViewer\";")   // 機器の登録一覧に出る名前
                c.setRequestProperty("Connection", "close")
                if (body != null) {
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                    c.setRequestProperty("SOAPACTION", action)
                    c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val status = c.responseCode
                val answer = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes() }
                    ?.toString(Charsets.UTF_8) ?: ""
                if (status >= 400) throw failure(status, text(answer, "errorCode").toIntOrNull())
                return answer
            } finally {
                c.disconnect()
            }
        } catch (e: Failure) {
            throw e
        } catch (_: SocketTimeoutException) {
            throw Failure(0, "レコーダーから応答がありません")
        } catch (e: java.io.IOException) {
            if (e is java.net.ConnectException && refused(host, port))
                throw Asleep("レコーダーが眠っています。本体かリモコンで電源を入れてください")
            throw Failure(0, "レコーダーにつながりません: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun failure(status: Int, code: Int?): Failure = Failure(code ?: status, when {
        code == null && status == 403 -> "レコーダーに登録されていません。レコーダーの「設定」→「通信設定」→「ホームサーバー設定」→「未登録機器一覧」で SlingerViewer を登録してください"
        code == 804 -> "この予約はもうありません"
        code == 820 -> "この番組は操作できませんでした(保護されているか、もうありません)"
        code == 831 -> "受信できない局なので、予約できません(契約が必要な局かもしれません)"
        code == 880 -> "レコーダーの電源が切れているため、できませんでした"
        else -> "レコーダーが受け付けませんでした(エラー ${code ?: "HTTP $status"})"
    })

    private class Service(val type: String, val path: String)

    companion object {
        const val HDD = "HDD"
        const val USB = "USBHDD"
        private const val PORT = 64220
        private const val XSRS = "<xsrs xmlns=\"urn:schemas-xsrs-org:metadata-1-0/x_srs/\">"
        private val SCHEDULE = Service("urn:schemas-xsrs-org:service:X_ScheduledRecording:2", "/XSRS")
        private val CONTROL = Service("urn:schemas-s-bras-org:service:X_PvrControl:1", "/X_PvrControl")

        val MODES = listOf("100" to "DR(放送のまま)", "210" to "XR", "220" to "XSR", "230" to "SR", "240" to "LSR",
            "250" to "LR", "260" to "ER", "270" to "EER(長時間)")
        val DESTS = listOf(HDD to "レコーダーのHDD", USB to "USBのHDD")
        fun modeName(v: String) = MODES.firstOrNull { it.first == v }?.second?.substringBefore('(') ?: v

        /** genre(ARIBの大分類)の名前 */
        val GENRES = listOf("ニュース・報道", "スポーツ", "情報・ワイドショー", "ドラマ", "音楽", "バラエティ", "映画", "アニメ・特撮",
            "ドキュメンタリー・教養", "劇場・公演", "趣味・教育", "福祉")

        /** 毎回録画の選択肢。毎週は、番組の曜日のものだけ */
        fun repeats(start: Long): List<Pair<String, String>> {
            val c = java.util.Calendar.getInstance(JST).apply { timeInMillis = start }
            val day = (c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7   // 月=0
            return listOf("1" to "しない", "S001" to "番組名で毎回", "w${day + 1}" to "毎週${"月火水木金土日"[day]}曜日",
                "w15" to "月〜金", "w16" to "月〜土", "d" to "毎日")
        }

        private val JST: TimeZone = TimeZone.getTimeZone("Asia/Tokyo")
        private val ITEM = Regex("(?s)<item id=\"([^\"]*)\">(.*?)</item>")
        private val CHANNEL = Regex("<scheduledChannelID broadcastingType=\"(\\d+)\"[^>]*>0x([0-9a-fA-F]+)<")

        private fun iso(zone: String) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss$zone", Locale.US).apply { timeZone = JST }

        /** 宮城の地デジ: リモコンの番号 → 局の番号(service_id) */
        private val MIYAGI = mapOf(1 to 0x4410, 2 to 0x4408, 3 to 0x4400, 4 to 0x4420, 5 to 0x4428, 8 to 0x4418)

        /** 局 → (放送の種類, 局の番号)。わからなければ null */
        fun channelOf(ch: Channel): Pair<Int, Int>? {
            val band = Band.of(ch) ?: return null
            val n = Band.numberOf(ch, band).toIntOrNull() ?: return null
            if (band != Band.TERRESTRIAL) return band.type to n
            val sub = if (ch.digits.length == 3) (ch.digits.last() - '1').coerceAtLeast(0) else 0
            return MIYAGI[n]?.let { band.type to it + sub }
        }

        /** (放送の種類, 局の番号) → 局名 */
        fun channelName(channels: List<Channel>, type: Int, service: Int): String =
            (channels + ChannelPresets.all).firstOrNull { channelOf(it) == type to service }?.name
                ?: (channels + ChannelPresets.all).firstOrNull { type == 2 && channelOf(it) == type to (service and 0xFFF8) }?.name
                ?: "${Band.values().firstOrNull { it.type == type }?.label ?: ""} $service".trim()

        /** 要素の順番と、時刻の「+09:00」は、この形でないと断られる */
        fun elements(r: Reservation): String = "$XSRS<item id=\"${r.id}\"><title>${escape(r.title)}</title>" +
            "<scheduledStartDateTime>${iso("'+09:00'").format(Date(r.start))}</scheduledStartDateTime>" +
            "<scheduledDuration>${r.seconds}</scheduledDuration>" +
            "<scheduledConditionID>${r.repeat}</scheduledConditionID>" +
            "<scheduledChannelID broadcastingType=\"${r.type}\" channelType=\"2\">0x%04x</scheduledChannelID>".format(r.service) +
            (if (r.matching.isEmpty()) "" else "<desiredMatchingID type=\"SI_PROGRAMID\">${r.matching}</desiredMatchingID>") +
            "<desiredQualityMode>${r.mode}</desiredQualityMode><priorityFlag>0</priorityFlag>" +
            "<recordDestinationID>${r.dest}</recordDestinationID>" +
            "<portableRecordFile target=\"preselect\" transferPath=\"none\"></portableRecordFile></item></xsrs>"

        private fun text(x: String, tag: String) =
            Regex("(?s)<$tag(?: [^>]*)?>(.*?)</$tag>").find(x)?.let { unescape(it.groupValues[1]).trim() } ?: ""

        private fun number(x: String, tag: String) = text(x, tag).toIntOrNull() ?: 0
        private fun time(x: String) = text(x, "scheduledStartDateTime").take(19).let {
            try { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = JST }.parse(it)!!.time }
            catch (_: java.text.ParseException) { 0L }
        }
        private fun channel(x: String): Pair<Int, Int> =
            CHANNEL.find(x)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt(16) } ?: (0 to 0)

        private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&")

        private val MAC = Regex("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")

        /** 起こす合図(Wake on LAN)の中身 */
        private fun magic(mac: String): ByteArray {
            val m = mac.split(":").map { it.toInt(16).toByte() }.toByteArray()
            return ByteArray(102) { if (it < 6) 0xFF.toByte() else m[it % 6] }
        }

        /** 相手はいるのに受け口が閉じているか(HttpURLConnection の例外からは、回線が無いときと見分けられない) */
        private fun refused(ip: String, port: Int): Boolean = try {
            Socket().use { it.connect(InetSocketAddress(ip, port), 2000) }
            false
        } catch (e: java.io.IOException) { e.message?.contains("ECONNREFUSED") == true }

        /** 家のLANに起こす合図を送り、受け口が開くまで待つ。macs は「,」区切り(有線と無線) */
        private fun wake(ip: String, port: Int, macs: String, seconds: Int = 45): Boolean {
            val start = System.nanoTime()
            while (true) {
                val passed = (System.nanoTime() - start) / 1_000_000_000
                if (passed >= seconds) return false
                if (passed < 10) try {
                    DatagramSocket().use { s ->
                        s.broadcast = true
                        val to = InetAddress.getByName(ip.substringBeforeLast('.') + ".255")
                        for (mac in macs.split(",")) magic(mac).let { s.send(DatagramPacket(it, it.size, to, 9)) }
                    }
                } catch (_: java.io.IOException) {}
                try {
                    Socket().use { it.connect(InetSocketAddress(ip, port), 2000) }
                    return true
                } catch (_: java.io.IOException) {}
                Thread.sleep(1000)
            }
        }

        /** 家のLANからレコーダーを探す。見つかれば IP、無ければ null */
        fun find(): String? = DatagramSocket().use { s ->
            val ask = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
                "ST: ${SCHEDULE.type}\r\n\r\n").toByteArray()
            s.soTimeout = 3500
            repeat(2) { s.send(DatagramPacket(ask, ask.size, InetAddress.getByName("239.255.255.250"), 1900)) }
            val end = System.currentTimeMillis() + 3500
            val p = DatagramPacket(ByteArray(2048), 2048)
            try {
                while (System.currentTimeMillis() < end) {
                    p.length = 2048
                    s.receive(p)
                    if (String(p.data, 0, p.length).contains("Sony-BDZ")) return@use p.address.hostAddress
                }
            } catch (_: SocketTimeoutException) {}
            null
        }
    }
}
