package com.example.slingerviewer

/** リモコンのボタン。name はレコーダーに送るキーの名前(X_InputRemoteKey)。空のものは MainActivity が別に扱う */
data class RemoteKey(val id: String, val label: String, val name: String)

object RemoteKeys {
    val all: List<RemoteKey> = listOf(
        RemoteKey("power", "電源", ""),
        RemoteKey("blue", "青", "BLUE"), RemoteKey("red", "赤", "RED"),
        RemoteKey("green", "緑", "GREEN"), RemoteKey("yellow", "黄", "YELLOW"),
        RemoteKey("guide", "番組表", "PROGRAM_LIST"),
        RemoteKey("up", "▲", "UP"), RemoteKey("down", "▼", "DOWN"),
        RemoteKey("left", "◀", "LEFT"), RemoteKey("right", "▶", "RIGHT"), RemoteKey("ok", "決定", "EXEC"),
        RemoteKey("back", "戻る", "BACK"), RemoteKey("option", "オプション", "TOOL"), RemoteKey("home", "ホーム", "HOME"),
        RemoteKey("prev", "|◀◀ 前", "PREV"), RemoteKey("replay", "10秒戻し", "REPLAY"),
        RemoteKey("advance", "15秒送り", "SKIP"), RemoteKey("next", "次 ▶▶|", "NEXT"),
        RemoteKey("rew", "◀◀ 早戻し", "FR"), RemoteKey("play", "▶ 再生", "PLAY"), RemoteKey("ff", "早送り ▶▶", "FF"),
        RemoteKey("rec", "● 録画", "REC"), RemoteKey("pause", "❚❚ 一時停止", "PAUSE"), RemoteKey("stop", "■ 停止", "PLAY_STOP"),
        RemoteKey("display", "画面表示", "DISPLAY"),
        RemoteKey("ch_up", "CH ＋", "CH_UP"), RemoteKey("ch_down", "CH −", "CH_DOWN"),
        RemoteKey("info", "番組説明", "TITLE_INFO"), RemoteKey("delete", "削除", "CLEAR"),
        RemoteKey("write", "書込み", "MARK"), RemoteKey("dbutton", "d", "D"),
        RemoteKey("eject", "開/閉", "OPEN_CLOSE"), RemoteKey("audio", "音声", "AUDIO_SELECT"),
        RemoteKey("subtitle", "字幕", "CAPTION_SELECT"), RemoteKey("menu", "メニュー", "DVD_MENU"),
        RemoteKey("tv_terrestrial", "地デジ", "DTRR"), RemoteKey("tv_bs", "BS", "BS"),
        RemoteKey("tv_cs", "CS", "CS"), RemoteKey("tenkey", "10キー", "BS_10KEY"),
    ) + (1..12).map { RemoteKey("ch$it", "$it", if (it == 10) "10KEY_0" else "10KEY_$it") }
    val byId: Map<String, RemoteKey> = all.associateBy { it.id }
}
