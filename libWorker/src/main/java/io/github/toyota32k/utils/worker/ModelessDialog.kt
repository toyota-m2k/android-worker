package io.github.toyota32k.utils.worker

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import io.github.toyota32k.compose.dialog.UtComposeDialog
import io.github.toyota32k.compose.dialog.UtComposeTask
import io.github.toyota32k.compose.dialog.UtComposeTaskManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * モードレスダイアログの本体。
 * タスク（UtComposeTask）は close() されるまで終わらない。これにより、ViewModel の寿命を Worker の処理に合わせる。
 */
internal class ModelessDialog<T:ViewModel>(override val taskName:String): UtTaskWorker.IModelessDialog<T> {
    override lateinit var viewModel:T
        private set

    @Volatile
    override var keepModelessDialog:Boolean = true

    /** close() されたら、ダイアログの結果が入る */
    private val closing = CompletableDeferred<UtComposeDialog.Status>()

    override fun close(positive: Boolean) {
        if (closing.complete(if (positive) UtComposeDialog.Status.POSITIVE else UtComposeDialog.Status.NEGATIVE)) {
            keepModelessDialog = false
            workerLogger.debug("modeless dialog closing... (taskName=$taskName, positive=$positive)")
        }
    }

    /**
     * タスクを開始し、ViewModel ができるまで待つ。
     * @return false: 同じ名前のタスクが実行中
     */
    suspend fun open(viewModelClass:Class<T>, prepareDialog:()->UtComposeDialog):Boolean {
        try {
            return withContext(Dispatchers.Main.immediate) {
                // 実行中のタスクと同じ名前で launch すると、何もせずに実行中の Job が返り、区別できない。
                // メインスレッド上で、確認から launch まで中断せずに行う。
                if (UtComposeTaskManager.isRunning(taskName)) {
                    workerLogger.warn("task is already running. (taskName=$taskName)")
                    return@withContext false
                }
                val ready = CompletableDeferred<Boolean>()
                val job = UtComposeTask.launch(taskName) {
                    try {
                        viewModel = ViewModelProvider(this)[viewModelClass]
                    } catch (e:Throwable) {
                        ready.completeExceptionally(e)
                        return@launch
                    }
                    ready.complete(true)
                    run(prepareDialog)
                }
                // ほかのスレッドが同じ名前のタスクを割り込ませた場合や、開始前にキャンセルされた場合に、待ち続けないようにする。
                job.invokeOnCompletion { ready.complete(false) }
                ready.await()
            }
        } catch (e:Throwable) {
            // 待っている間に Worker がキャンセルされた場合など。呼び出し元に渡せないので、ここで閉じる。
            close()
            throw e
        }
    }

    /**
     * タスクの中身（メインスレッドで動作）
     */
    private suspend fun UtComposeTask.run(prepareDialog:()->UtComposeDialog) = coroutineScope {
        var dialog:UtComposeDialog? = null
        launch {
            val status = closing.await()
            dialog?.complete(status)
        }
        // Activity が閉じても、表示要求はタスクに残り、次に前面に来たホストが描き直す。
        // このループは、処理中にダイアログだけが閉じた（戻るボタンやダイアログ自身の complete()）ときに開き直すためのもの。
        while (keepModelessDialog && !closing.isCompleted) {
            try {
                val next = prepareDialog()
                if (closing.isCompleted) break
                dialog = next
                showDialog(next)
                workerLogger.debug("modeless dialog dismissed. (taskName=$taskName, keep=$keepModelessDialog)")
            } catch (e:CancellationException) {
                throw e
            } catch (e:Throwable) {
                // ダイアログを表示できなくても、Worker の処理は続ける。
                workerLogger.error(e, "cannot show modeless dialog. (taskName=$taskName)")
                break
            }
            yield()
        }
        // ダイアログがなくなっても、close() されるまでは ViewModel を維持する。
        closing.await()
        workerLogger.debug("modeless dialog closed. (taskName=$taskName)")
    }
}

@PublishedApi
internal suspend fun <T:ViewModel> openModelessDialog(taskName:String, viewModelClass:Class<T>, prepareDialog:()->UtComposeDialog): UtTaskWorker.IModelessDialog<T>? {
    val modeless = ModelessDialog<T>(taskName)
    return if (modeless.open(viewModelClass, prepareDialog)) modeless else null
}

internal suspend fun awaitTaskCatchingImpl(taskName:String, callback:suspend UtComposeTask.()->Unit) {
    try {
        UtComposeTask.awaitResult(taskName, block=callback)
    } catch (e:Throwable) {
        currentCoroutineContext().ensureActive()    // 呼び出し元のキャンセルは握りつぶさない
        workerLogger.error(e, "task failed. (taskName=$taskName)")
    }
}

internal suspend fun <T> safeAwaitTaskResultImpl(defValue:T, taskName:String, callback:suspend UtComposeTask.()->T):T {
    return try {
        UtComposeTask.awaitResult(taskName, block=callback)
    } catch (e:Exception) {
        currentCoroutineContext().ensureActive()    // 呼び出し元のキャンセルは握りつぶさない
        workerLogger.error(e, "task failed. (taskName=$taskName)")
        defValue
    }
}
