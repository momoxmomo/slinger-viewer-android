package com.example.slingerviewer

import java.text.Normalizer

/**
 * 最初から入れておく局。BS/CSは全国共通。地デジは地域で違い、ここでは宮城県のもの(「地デジ」のあと、リモコンの番号を1回押す)。
 * 出典(2026-12-25 確認): スカパー!公式の番組表、放送サービス高度化推進協会(A-PAB)のBS放送局一覧、
 * 総務省東北総合通信局の資料と各局の番組表(宮城)。
 */
object ChannelPresets {

    private const val MIYAGI = """
        3 NHK総合
        2 NHK Eテレ
        1 TBCテレビ
        4 ミヤギテレビ
        5 KHB東日本放送
        8 仙台放送
    """

    private const val BS = """
        101 NHK BS
        141 BS日テレ
        151 BS朝日
        161 BS-TBS
        171 BSテレ東
        181 BSフジ
        191 WOWOWプライム
        192 WOWOWライブ
        193 WOWOWシネマ
        200 BS10
        201 BS10プレミアム
        211 BS11
        222 BS12 トゥエルビ
        231 放送大学
        234 グリーンチャンネル
        236 アニマックス
        242 J SPORTS 1
        243 J SPORTS 2
        244 J SPORTS 3
        245 J SPORTS 4
        251 BS釣りビジョン
        252 WOWOWプラス
        255 時代劇専門チャンネル
        256 ディズニー・チャンネル
        260 J:COM BS
        265 BSよしもと
    """

    private const val CS = """
        055 ショップチャンネル
        161 QVC
        218 東映チャンネル
        219 衛星劇場
        223 映画・チャンネルNECO
        227 ザ・シネマ
        240 ムービープラス
        250 スカイA
        254 GAORA SPORTS
        257 日テレジータス
        262 ゴルフネットワーク
        290 TAKARAZUKA SKY STAGE
        292 日本映画専門チャンネル
        293 ファミリー劇場
        294 ホームドラマチャンネル
        295 MONDO TV
        296 TBSチャンネル1
        297 TBSチャンネル2
        298 テレ朝チャンネル1
        299 テレ朝チャンネル2
        300 日テレプラス
        301 メ〜テレNEXT
        305 チャンネル銀河
        307 フジテレビONE
        308 フジテレビTWO
        309 フジテレビNEXT
        310 V☆パラダイス
        311 アクションチャンネル
        312 Dlife
        314 LaLa TV
        316 ミステリーチャンネル
        317 KBS World
        318 Mnet
        321 ミュージック・ジャパンTV
        322 スペースシャワーTV
        323 MTV
        324 ミュージック・エア
        325 MUSIC ON! TV
        329 歌謡ポップスチャンネル
        330 キッズステーション
        331 カートゥーン ネットワーク
        333 アニメシアターX(AT-X)
        339 ディズニージュニア
        340 ディスカバリーチャンネル
        341 アニマルプラネット
        342 ヒストリーチャンネル
        343 ナショナル ジオグラフィック
        349 日テレNEWS24
        351 TBS NEWS
        353 BBCニュース
        354 CNNj
        363 囲碁・将棋チャンネル
        800 スポーツライブ+
        801 スカチャン1
    """

    private fun parse(text: String, pre: String) = text.trim().lines().map {
        val (digits, name) = it.trim().split(" ", limit = 2)
        Channel(name, digits, pre)
    }

    val all: List<Channel> by lazy { parse(MIYAGI, "地デジ") + parse(BS, "BS") + parse(CS, "CS") }

    /** 同じ局か(名前を変えていても、放送の種類と番号が同じなら同じ局) */
    fun same(a: Channel, b: Channel) = a.digits == b.digits && a.pre.trim() == b.pre.trim()

    /** 表記のゆれ(全角・空白・「フジテレビ」と「フジ」)をそろえて、名前から局を探す */
    fun find(name: String): Channel? {
        val n = normalize(name)
        return if (n.isEmpty()) null else all.firstOrNull { normalize(it.name) == n }
    }

    private fun normalize(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()
        .replace("フジテレビ", "フジ").replace(Regex("[\\s・]"), "")
}
