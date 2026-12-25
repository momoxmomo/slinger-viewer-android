# Slinger Viewer(Android版)

Slingbox M1/M2 + [Slinger](https://github.com/GerryDazoo/Slinger) サーバーの映像を見ながら、ソニーのブルーレイレコーダーを家のLAN経由で操作するアプリです。
BDZ-EW510 で確認しています。パソコン版は [slinger-viewer-desktop](https://github.com/momoxmomo/slinger-viewer-desktop) です。

- **チャンネル**: 押すと選局。長押しで編集・削除、長押しのまま動かして並べ替え(地デジは宮城県の局だけ)
- **リモコン**: レコーダーのリモコン
- **録画**: 予約・おまかせの変更と取り消し、録画の再生・説明・保護・改名・削除
- 裏に回ると音声だけ再生し、受信が止まると自動でつなぎ直します
- 小さいスマホ、タブレット、折りたたみ、分割画面に合わせて配置が変わります

## 番組表について

番組表(EPG)の取得と表示は入っていません。このため、新しい録画予約はレコーダー本体や純正のサービスで行います。

## ビルド

配布用のAPKはありません。Android Studio で開いて実行するか、`./gradlew :app:assembleDebug` を実行してください(Android 7.0以上)。
libVLC(LGPL)は初回に自動で取得されます。

## 初回設定

1. 映像を押して「⋮」→「サーバー設定」で、Slinger サーバーのIPを入れる
2. 「レコーダーのIP」は「自動で探す」で入れられます。断られるときは、レコーダーの「ホームサーバー設定」の「未登録機器一覧」で SlingerViewer を登録する
3. 見ない局は「一覧に出す局を選ぶ」で外す

- 映像を見られるのは同時に1台だけです
- 電源を切ってしばらくたったレコーダーは接続を断ります。家のLANでは Wake on LAN で自動的に起こします(一度つながったあとから使えます)
- Slinger のHTTPには認証がありません。ポートをインターネットに公開しないでください。外出先からは Tailscale アプリをオンにし、「外出先のIP」にサーバーのTailscaleのIPを入れると、自宅につながらないときに自動で切り替わります(レコーダーの操作には、家のLANへの中継設定も必要です)

## 参考・関連

- [Slinger](https://github.com/GerryDazoo/Slinger): Slingboxの映像を配信するサーバー(別途必要)
- [hiroaki0923/bdzbridge](https://github.com/hiroaki0923/bdzbridge)(MIT): レコーダーとの通信形式の文書を参考にしました

ソニー、Slingboxなどの各社とは関係のない、個人が作った非公式のアプリです。動作は保証しません。
