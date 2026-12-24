# android-worker

WorkManager の Worker を使いやすくするライブラリです。

| クラス | 用途 |
|---|---|
| `InProcWorker` | プロセスの生存中だけ動く Worker。`withContext()` の代わりに、処理をラムダで渡せる |
| `InProcForegroundWorker` | `InProcWorker` のフォアグラウンド版。通知で進捗を表示できる |
| `UtTaskWorker` | `doWork()` からダイアログやメッセージボックスを表示できる Worker の基底クラス |

- minSdk は 26 です。
- ダイアログの表示には [android-compose-dialog](https://github.com/toyota-m2k/android-compose-dialog) を使います（3.0 以降）。

## UtTaskWorker でダイアログを表示する

### 1. Activity に UtComposeDialogHost を置く

ダイアログは `UtComposeDialogHost` が描きます。これがないと Worker の処理は進みますが、**ダイアログは表示されません**。
`setContent` の中で、画面全体を包むように置いてください。

```kotlin
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                UtComposeDialogHost {
                    MainScreen()
                }
            }
        }
    }
}
```

### 2. Worker からプログレスダイアログを表示する

```kotlin
class DemoWorker(context: Context, params: WorkerParameters) : UtTaskWorker(context, params) {
    override suspend fun doWork(): Result {
        val modeless = showModelessDialog<ProgressViewModel>("demo") { ProgressDialog() }
            ?: return error("already running")
        modeless.executeOn { vm ->
            vm.onCancel { /* 処理を中止する */ }
            // 時間のかかる処理。vm を通して進捗を表示する
        }
        return succeeded()
    }
}
```

ダイアログと ViewModel の例は、サンプルアプリの [ProgressDialog.kt](app/src/main/java/io/github/toyota32k/worker/sample/ProgressDialog.kt) を参照してください。

- `executeOn` を抜けると、正常終了・例外・キャンセルのどの場合もダイアログが閉じます。`executeOn` を使わない場合は、必ず `close()` を呼んでください。
- 同じ名前のタスクが実行中なら、`showModelessDialog` は null を返します。閉じるアニメーションの間も実行中とみなされます。
- 処理中にダイアログだけが閉じたときは、`keepModelessDialog` が true（既定）なら開き直します。そのたびに `prepareDialog` が呼ばれるので、毎回新しいインスタンスを返してください。
- ViewModel は `close()` されるまで破棄されません。
- ダイアログの `parentVisibilityOption` の既定は `HIDE_AND_SHOW` です。Worker のダイアログが出ている間、ユーザーが開いていたダイアログは隠れます。隠したくない場合は `NONE` を指定してください。

## Foreground Worker を使う場合

AndroidManifest.xmlに以下を追加してください。
これがないと、Foreground Workerが動作しません（強制終了します）。

```xml
<manifest>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC"/>
    <application>
        <service
            android:name="androidx.work.impl.foreground.SystemForegroundService"
            android:foregroundServiceType="dataSync"
            tools:node="merge" />
    </application>
</manifest>
```

Foreground Workerでは通知を使用しますので、通知のパーミッション（android.permission.POST_NOTIFICATIONS）設定も必要です。
AndroidManifest.xml への記載と、実行時のパーミッション要求を実装してください。
（少なくともAndroid16まで、パーミッションがなくても、Foreground Workerは動作するようですが、本来の要件を満たすためパーミッションの設定を推奨します。）

実行時の要求には、android-compose-dialog の `requestPermission` が使えます。

```kotlin
UtComposeTask.launch("start") {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        requestPermission(Manifest.permission.POST_NOTIFICATIONS)
    }
    DemoWorker.start(applicationContext)
}
```

## 2.x から 3.0 への移行

3.0 で、android-dialog（View 版）への依存をなくし、android-compose-dialog（Compose 版）に置き換えました。View 版のダイアログを使う場合は、2.x を使い続けてください。

### 手順

1. `minSdk` を 26 以上にする。
2. `compileSdk` を 37.1 以上にする（Compose 1.13 の要件）。`version = release(37) { minorApiLevel = 1 }` と書く。
3. Activity に `UtComposeDialogHost` を置く。
4. Worker から表示するダイアログを、`UtDialog` から `UtComposeDialog` に書き換える（[android-dialog からの移行](https://github.com/toyota-m2k/android-compose-dialog/blob/main/doc/migration-ja.md)）。
5. 下の表に従って、Worker を書き換える。

`InProcWorker`、`InProcForegroundWorker`、`NotificationProcessor`、`WorkerParams` の使い方は変わりません。

### API の対応

| 2.x | 3.0 |
|---|---|
| `showModelessDialog<T: UtDialogViewModel>(name) { UtDialog }` | `showModelessDialog<T: ViewModel>(name) { UtComposeDialog }`（ラムダの引数 `UtDialogOwner` はなし） |
| `IModelessDialog<T: UtDialogViewModel>` | `IModelessDialog<T: ViewModel>` |
| `launchTask`、`awaitTask`、`awaitTaskCatching`、`awaitTaskResult`、`safeAwaitTaskResult` | 同じ名前。ラムダのレシーバが `IUtImmortalTask` から `UtComposeTask` に変わる |
| `enableForeground`、`notifyMessage`、`notifyProgress`、`executeOneTimeWorker` | 同じ |
| `withActivity`、`getMortalActivity`、`withMortalActivity` | 廃止。前面の Activity を取り出す API が android-compose-dialog にないため |
| `ModelessDialogInfo` | 廃止（内部クラスにした）。`IModelessDialog` を使う |

### 例外とキャンセルの違い

| 場面 | 2.x | 3.0 |
|---|---|---|
| `awaitTask`、`awaitTaskResult` を、同じ名前のタスクの実行中に呼んだ | `IllegalStateException` | `UtTaskBusyException`（`IllegalStateException` の派生クラス） |
| `launchTask` を、同じ名前のタスクの実行中に呼んだ | 何もせずに終わる、新しい `Job` を返す | **実行中のタスクの `Job`** を返す。`join()` すると終わるまで待ち、`cancel()` すると実行中のタスクが止まる |
| `awaitTask`、`awaitTaskResult`、`safeAwaitTaskResult` を待っている間に、Worker がキャンセルされた | タスクが終わるまで待つ | すぐに `CancellationException` を投げる。タスク（表示中のダイアログ）は残って動き続ける |
| `safeAwaitTaskResult` を待っている間に、Worker がキャンセルされた（戻り値） | `defValue` を返す | `CancellationException` を投げる |
| `showModelessDialog` の ViewModel を作れなかった | 待ち続ける | 例外を投げる |
| Activity がないときの `close()` | Activity が前面に来るまで閉じない | すぐに閉じる |

`awaitTaskCatching` の動作（同じ名前のタスクが実行中なら、待たずに戻る。タスクの例外は投げない。Worker のキャンセルは投げる）は変わりません。
