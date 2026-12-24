package io.github.toyota32k.worker.sample

import android.content.Context
import androidx.work.Data
import androidx.work.WorkerParameters
import io.github.toyota32k.compose.dialog.showConfirmMessageBox
import io.github.toyota32k.utils.worker.NotificationProcessor
import io.github.toyota32k.utils.worker.UtTaskWorker
import io.github.toyota32k.utils.worker.WorkerParams

class DemoWorker(context: Context, params: WorkerParameters) : UtTaskWorker(context, params) {
    companion object {
        fun start(context: Context, foreground: Boolean = false, durationInSeconds: Long = 60) {
            val params = DemoParams(foreground, durationInSeconds)
            executeOneTimeWorker<DemoWorker>(context, params.produce())
        }
    }
    class DemoParams(inputData: Data?) : WorkerParams(inputData) {
        constructor(foreground:Boolean, durationInSeconds:Long) : this(null) {
            this.foreground = foreground
            this.durationInSeconds = durationInSeconds
        }
        var durationInSeconds: Long by delegate.longNonnull(60) // 秒数
        var foreground: Boolean by delegate.booleanFalse
    }

    override suspend fun doWork(): Result {
        val title = "DemoWorker"
        val text = "Running demo task"
        val icon = NotificationProcessor.DEFAULT_DOWNLOAD_ICON
        val params = DemoParams(inputData)
        val taskName = if (params.foreground) {
            if (!enableForeground(title, text, icon)) {
                awaitTask("demoWorkerTaskInForeground") {
                    showConfirmMessageBox("Foreground Worker", "Foreground notification is not allowed.")
                }
                return error("Failed to enable foreground notification")
            }
            "demoWorkerTaskInForeground"
        } else {
            "demoWorkerTask"
        }
        val modeless = showModelessDialog<ProgressDialog.ProgressViewModel>(taskName) { ProgressDialog() } ?: return error("Failed to show dialog")
        // 正常終了・例外・キャンセルのどの場合も、executeOn を抜けるときにダイアログが閉じる
        modeless.executeOn { vm ->
            vm.message.value = if (params.foreground) "UtTaskWorker (Foreground)" else "UtTaskWorker"
            val finished = runDemoWork(vm, params.durationInSeconds) { completed, percent ->
                notifyProgress(completed, percent)      // enableForeground() していなければ何もしない
            }
            if (finished) {
                vm.awaitClose()
            }
        }
        return succeeded()
    }
}