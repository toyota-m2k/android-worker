package io.github.toyota32k.utils.worker

import android.app.Application
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.toyota32k.compose.dialog.UtComposeDialog
import io.github.toyota32k.compose.dialog.UtComposeTask
import io.github.toyota32k.compose.dialog.UtComposeTaskManager
import io.github.toyota32k.logger.UtLog
import kotlinx.coroutines.Job
import java.util.UUID

/**
 * UI（ダイアログ）が利用可能な（==UtComposeTaskと連携する）Workerの基底クラス
 *
 *   - プロセスが再起動するとWorkerを再起動する。
 *   - doWork()からUI（ダイアログやメッセージボックス）を表示できる。
 *   - UI を表示するには、Activity に UtComposeDialogHost を置いておく必要がある。
 *   - ただし、UI側からの監視はできないので、doWork()内で処理が完結する必要がある。
 *   - UI側からは、実行しているかどうかチェックもできないので、重複実装を禁止するなら doWork()にその手の実装を入れる必要がある。
 */
abstract class UtTaskWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        val logger: UtLog = workerLogger

        inline fun <reified T: CoroutineWorker> executeOneTimeWorker(context: Context, data: Data): UUID {
            val req = OneTimeWorkRequest.Builder(T::class.java)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(data)
                .build()
            WorkManager.getInstance(context).enqueue(req)
            return req.id
        }
    }

    init {
        // Activity より先に Worker が起動した場合（プロセス再起動後の再実行など）でも、
        // タスク内で AndroidViewModel や文字列リソースを使えるようにしておく。
        if (UtComposeTaskManager.application == null) {
            UtComposeTaskManager.application = context.applicationContext as? Application
        }
    }

    // region Basic Utilities

    protected fun error(message:String):Result {
        logger.error(message)
        return Result.failure(workDataOf("error" to message))
    }
    protected fun succeeded():Result {
        logger.debug("worker succeeded.")
        return Result.success()
    }
    protected fun succeeded(data: Data):Result {
        logger.debug("worker succeeded.")
        return Result.success(data)
    }


    /**
     * UtTaskWorker から操作するモードレスダイアログ
     *
     * [viewModel] は、close() が呼ばれるまで（ダイアログだけが先に閉じても）破棄されない。
     */
    interface IModelessDialog<T:ViewModel> {
        val taskName:String
        val viewModel:T

        /**
         * true（既定）の間は、close() より先にダイアログだけが閉じても、開き直す。
         */
        @get:MainThread
        @set:MainThread
        var keepModelessDialog:Boolean

        /**
         * ダイアログを閉じて、タスクを終わらせる（終わるのは待たない）。
         * どのスレッドから、何度呼んでもよい。2 回目以降は何もしない。
         * [executeOn] を使わない場合は、例外やキャンセルのときも含めて、必ず呼び出すこと。
         */
        fun close(positive:Boolean=false)
    }

    inline fun <T:ViewModel> IModelessDialog<T>.executeOn(action: (T)->Unit) {
        try {
            logger.debug("modeless dialog action starting... (taskName=$taskName)")
            action(viewModel)
            logger.debug("modeless dialog action completed. (taskName=$taskName)")
        } finally {
            close()
        }
    }

    /**
     * モードレスダイアログを表示する。（キャンセルボタン付きプログレスダイアログを想定）
     * ビューモデルが作成されるまで待機する。ダイアログが実際に表示されるのは待たない。
     * （UtComposeDialogHost を置いた Activity がなければ、前面に来たときに表示される。）
     * ダイアログの操作はViewModelを通して行う。
     *
     * @param taskName      タスク名
     * @param prepareDialog ダイアログを作る関数。メインスレッドで呼ばれる。開き直すたびに呼ばれるので、毎回新しいインスタンスを返すこと。
     * @return 同じ名前のタスクが実行中なら null。（閉じるアニメーションの間は、まだ実行中とみなされる。）
     */
    protected suspend inline fun <reified T: ViewModel> showModelessDialog(
        taskName:String,
        noinline prepareDialog:()->UtComposeDialog
        ):IModelessDialog<T>? = openModelessDialog(taskName, T::class.java, prepareDialog)

    /**
     * タスクを開始する（終わるのを待たない）。
     * 同じ名前のタスクが実行中なら、何もしないで、実行中のタスクの Job を返す。
     */
    protected fun launchTask(taskName:String=this::class.java.name, callback:suspend UtComposeTask.()->Unit):Job = UtComposeTask.launch(taskName, block=callback)

    /**
     * タスクを実行し、終わるのを待つ。タスクで発生した例外はスローする。
     * 同じ名前のタスクが実行中なら UtTaskBusyException をスローする。
     */
    protected suspend fun awaitTask(taskName:String=this::class.java.name, callback:suspend UtComposeTask.()->Unit) = UtComposeTask.awaitResult(taskName, block=callback)

    /**
     * タスクを実行し、終わるのを待つ。タスクで発生した例外（同じ名前のタスクが実行中の場合を含む）はログに出力し、スローしない。
     * ただし、呼び出し元（Worker）がキャンセルされた場合は CancellationException をスローする。
     */
    protected suspend fun awaitTaskCatching(taskName:String=this::class.java.name, callback:suspend UtComposeTask.()->Unit) = awaitTaskCatchingImpl(taskName, callback)

    /**
     * タスクを実行し、その結果を返す。例外については awaitTask() と同じ。
     */
    protected suspend fun <T> awaitTaskResult(taskName:String=this::class.java.name, callback:suspend UtComposeTask.()->T):T = UtComposeTask.awaitResult(taskName, block=callback)

    /**
     * タスクを実行し、その結果を返す。タスクで例外（同じ名前のタスクが実行中の場合を含む）が発生したら defValue を返す。
     * ただし、呼び出し元（Worker）がキャンセルされた場合は CancellationException をスローする。
     */
    protected suspend fun <T> safeAwaitTaskResult(defValue:T, taskName:String=this::class.java.name, callback:suspend UtComposeTask.()->T):T = safeAwaitTaskResultImpl(defValue, taskName, callback)

    // endregion

    // region Foreground Worker

    private var foregroundNotifier:NotificationProcessor? = null
    val foregroundEnabled get() = foregroundNotifier != null
    lateinit var notificationTitle:String
    lateinit var notificationText:String
    var notificationIcon:Int = 0

    /**
     * Workerのフォアグラウンド実行を開始する。
     * doWork()のできるだけ早いタイミングで呼び出すこと。
     * @param title 通知の初期タイトル
     * @param text 通知の初期テキスト
     * @param icon 通知の初期アイコン
     * @param notificationId 通知ID... デフォルト: 1
     * @param channelId 通知チャンネルID（省略可）
     * @param channelName 通知チャンネル名(省略可）
     * @return true: 処理継続可 / false: 権限がないので処理継続不可
     */
    protected suspend fun enableForeground(title:String, text:String, icon:Int, importance:Int= NotificationProcessor.DEFAULT_IMPORTANCE, notificationId:Int=1, channelId:String= NotificationProcessor.DEFAULT_CHANNEL_ID, channelName:String=NotificationProcessor.DEFAULT_CHANNEL_NAME ):Boolean {
        assert(notificationId>0)
        assert(!foregroundEnabled)

        notificationTitle = title
        notificationText = text
        notificationIcon = icon

        if (!NotificationProcessor.isPermitted(applicationContext)) {
            return NotificationProcessor.permissionOption == NotificationProcessor.PermissionOption.AS_BACKGROUND
        }

        foregroundNotifier = NotificationProcessor(applicationContext, channelId, channelName, importance, notificationId).apply {
            if (isPermitted) {
                val notification = initialNotification(title, text, icon)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setForeground(ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
                } else {
                    setForeground(ForegroundInfo(notificationId, notification))
                }
            }
        }
        return true
    }

    /**
     * フォアグラウンドWorkerの通知を更新する。（進捗なし：メッセージ用）
     */
    protected fun notifyMessage(completed:Boolean, title:String?=null, text:String?=null, icon:Int?=null) {
        foregroundNotifier?.apply {
            message(title?:notificationTitle, text?:notificationText, icon?:notificationIcon, !completed)
        }
    }

    /**
     * フォアグラウンドWorkerの通知を更新する。（進捗あり：プログレス用）
     */
    protected fun notifyProgress(completed:Boolean, progressInPercent:Int, title:String?=null, text:String?=null, icon:Int?=null) {
        foregroundNotifier?.apply {
            progress(progressInPercent, title ?: notificationTitle, text ?: notificationText, icon ?: notificationIcon, !completed)
        }
    }

    // endregion Foreground Worker

}