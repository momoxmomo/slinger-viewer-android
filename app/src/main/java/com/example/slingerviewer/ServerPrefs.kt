package com.example.slingerviewer

import android.content.Context

/**
 * Slingerサーバーの接続設定。
 * 既定値はSlinger本体の既定に合わせてある:
 *   映像   http://<host>:8080/slingbox/Main
 * リモコンと選局は、Slingerを通さずレコーダーに直接送る(Recorder)。
 */
class ServerPrefs(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("slinger_prefs", Context.MODE_PRIVATE)

    /** 自宅(家のLAN)のサーバーIP。旧版の "host" をそのまま使う */
    var homeHost: String
        get() = prefs.getString("host", "") ?: ""
        set(value) = prefs.edit().putString("host", value).apply()

    /** 外出先のサーバーIP(TailscaleのIP: 100.x.x.x など) */
    var awayHost: String
        get() = prefs.getString("away_host", "") ?: ""
        set(value) = prefs.edit().putString("away_host", value).apply()

    /** true なら外出先のIPを使う。Route が自動で決める */
    var useAway: Boolean
        get() = prefs.getBoolean("use_away", false)
        set(value) = prefs.edit().putBoolean("use_away", value).apply()

    /** いま使うサーバーIP */
    val host: String
        get() = if (useAway && awayHost.isNotBlank()) awayHost else homeHost

    var port: String
        get() = prefs.getString("port", "8080") ?: "8080"
        set(value) = prefs.edit().putString("port", value).apply()

    var streamPath: String
        get() = prefs.getString("stream_path", "/slingbox/Main") ?: "/slingbox/Main"
        set(value) = prefs.edit().putString("stream_path", value).apply()

    /** データ節約モード(低画質ストリームを使う)。切り替えは覚えておく */
    var dataSaver: Boolean
        get() = prefs.getBoolean("data_saver", false)
        set(value) = prefs.edit().putBoolean("data_saver", value).apply()

    /** データ節約用のストリームパス(Slinger側で低画質設定の名前をつけたもの) */
    var lowStreamPath: String
        get() {
            val v = prefs.getString("low_stream_path", "/slingbox/Low") ?: "/slingbox/Low"
            // 旧版は小文字(/slingbox/low)が初期値だった。Slingerのパスは大文字小文字を区別するので直す
            return if (v == "/slingbox/low") "/slingbox/Low" else v
        }
        set(value) = prefs.edit().putString("low_stream_path", value).apply()

    /** つなぎ先がSlingerか確かめるためのページ。映像のパスの名前に合わせる(例: /slingbox/Main なら /Remote/Main) */
    val remotePath: String
        get() = remotePathFor(streamPath)

    /** ソニーのレコーダーのIP(ポートを変えるなら「IP:番号」)。空なら使わない */
    var recorderHost: String
        get() = prefs.getString("recorder_host", "") ?: ""
        set(value) = prefs.edit().putString("recorder_host", value).apply()

    /** 眠ったレコーダーを起こすのに使う。つながったときに自動で覚える */
    var recorderMac: String
        get() = prefs.getString("recorder_mac", "") ?: ""
        set(value) = prefs.edit().putString("recorder_mac", value).apply()

    /** バッファ(ms。小さいほど低遅延)。PC版と同じ設定 */
    var cachingMs: Int
        get() = prefs.getInt("caching_ms", 500)
        set(value) = prefs.edit().putInt("caching_ms", value).apply()

    val isConfigured: Boolean
        get() = homeHost.isNotBlank() || awayHost.isNotBlank()

    /** 外出先の接続を使っているか */
    val away: Boolean
        get() = useAway && awayHost.isNotBlank()

    /** 実際につなぐ先「IP:ポート」。外出先なら外出先のIP */
    private val endpoint: String
        get() = "$host:$port"

    val streamUrl: String
        get() = "http://$endpoint${if (dataSaver && lowStreamPath.isNotBlank()) lowStreamPath else streamPath}"

    companion object {
        fun remotePathFor(streamPath: String): String {
            val name = streamPath.trim().trim('/').substringAfter('/', "")
            return if (name.isEmpty()) "/Remote" else "/Remote/$name"
        }
    }
}
