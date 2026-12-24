package io.github.toyota32k.worker.sample

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 時間のかかる処理の代わり。1 秒ごとに進捗を更新する。
 * @param notify 通知の更新（completed, percent）
 * @return true: 最後まで終わった / false: キャンセルボタンで中止した
 */
suspend fun runDemoWork(vm: ProgressDialog.ProgressViewModel, durationInSeconds: Long, notify: (Boolean, Int) -> Unit = { _, _ -> }): Boolean {
    val cancelled = CompletableDeferred<Unit>()
    vm.onCancel { cancelled.complete(Unit) }
    for (i in 1..durationInSeconds) {
        if (withTimeoutOrNull(1000) { cancelled.await() } != null) {
            return false
        }
        val percent = vm.setProgress(i, durationInSeconds)
        notify(i == durationInSeconds, percent)
    }
    vm.complete()
    return true
}
