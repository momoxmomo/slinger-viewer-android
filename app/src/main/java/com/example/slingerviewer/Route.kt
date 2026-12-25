package com.example.slingerviewer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.HttpURLConnection
import java.net.URL

/**
 * 自宅のIPと外出先のIP(Tailscaleなど)の、どちらにつなぐかを自動で決める。
 * 自宅のサーバーが答えれば直接、答えなければ外出先とみなす。
 */
object Route {

    /** つなぎ先を決めて、使える状態にする。時間がかかるのでメインスレッドでは呼ばない。onAway は外出先と判断したときに呼ぶ */
    fun prepare(context: Context, onAway: () -> Unit = {}) {
        val prefs = ServerPrefs(context)
        val home = prefs.awayHost.isBlank() ||
            (prefs.homeHost.isNotBlank() && onLan(context) && isSlinger(prefs.homeHost, prefs.port, prefs.remotePath))
        prefs.useAway = !home
        if (!home) onAway()
    }

    /** Wi-Fiか有線につながっているか。モバイル回線だけなら、自宅のサーバーを探さない(VPN使用中も中の回線で判断) */
    private fun onLan(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    /** よそのWi-Fiに同じIPの別の機器があっても間違えないよう、リモコンのページの答えで見分ける */
    private fun isSlinger(host: String, port: String, path: String): Boolean = try {
        request("$host:$port", path, 2000) { c ->
            c.responseCode == 200 || c.getHeaderField("Server").orEmpty().contains("Werkzeug")
        }
    } catch (_: Exception) {
        false
    }

    /** 接続テスト。つながれば null、だめなら理由 */
    fun check(endpoint: String, path: String): String? = try {
        request(endpoint, path, 5000) { c ->
            if (c.responseCode == 404) "サーバーは動いていますが、リモコンのパス $path がありません(404)" else null
        }
    } catch (e: Exception) {
        e.message ?: e.javaClass.simpleName
    }

    private fun <T> request(endpoint: String, path: String, timeoutMs: Int, read: (HttpURLConnection) -> T): T {
        val c = URL("http://$endpoint$path").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            return read(c)
        } finally {
            c.disconnect()
        }
    }
}
