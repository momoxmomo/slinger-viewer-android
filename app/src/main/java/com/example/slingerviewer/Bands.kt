package com.example.slingerviewer

/** 放送の種類。label は局の pre と同じ名前、type はレコーダーでの番号 */
enum class Band(val label: String, val type: Int) {
    TERRESTRIAL("地デジ", 2), BS("BS", 3), CS("CS", 4);

    companion object {
        /** 局の pre から放送の種類を決める。わからなければ null */
        fun of(ch: Channel): Band? {
            val keys = ch.pre.split(",", "、").map { it.trim() }
            return values().firstOrNull { it.label in keys }
        }

        /** 局の番号。地デジの3桁の番号(031など)はリモコンの番号(3)に直す */
        fun numberOf(ch: Channel, band: Band): String {
            val n = ch.digits.toIntOrNull() ?: return ch.digits
            return (if (band == TERRESTRIAL && ch.digits.length == 3) n / 10 else n).toString()
        }
    }
}
