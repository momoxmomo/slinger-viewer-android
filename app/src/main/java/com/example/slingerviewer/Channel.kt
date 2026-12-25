package com.example.slingerviewer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * テレビ局1件。
 * @param name   表示名(例: NHK総合)
 * @param digits 番号(例: 307)。地デジはリモコンの番号。数字のみ。
 * @param pre    放送の種類(地デジ / BS / CS)。名前は、赤外線で送っていた版の保存データに合わせたもの
 * @param post   赤外線で送っていた版の「後に送るキー」。今は使わない
 */
data class Channel(
    val name: String,
    val digits: String,
    val pre: String = "",
    val post: String = ""
)

/** 局の一覧をSharedPreferencesにJSONで保存する。 */
class ChannelStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("slinger_channels", Context.MODE_PRIVATE)

    fun load(): MutableList<Channel> {
        // まだ一度も保存していなければ、用意してある局を入れておく
        val raw = prefs.getString("list", null) ?: return ChannelPresets.all.toMutableList()
        val out = mutableListOf<Channel>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    Channel(
                        name = o.optString("name"),
                        digits = o.optString("digits"),
                        pre = o.optString("pre"),
                        post = o.optString("post")
                    )
                )
            }
        } catch (_: Exception) {
            // 壊れていたら空から始める
        }
        return out
    }

    fun save(list: List<Channel>) {
        val arr = JSONArray()
        for (c in list) {
            arr.put(
                JSONObject()
                    .put("name", c.name)
                    .put("digits", c.digits)
                    .put("pre", c.pre)
                    .put("post", c.post)
            )
        }
        prefs.edit().putString("list", arr.toString()).apply()
    }
}
