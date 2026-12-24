package io.github.toyota32k.worker.sample

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.toyota32k.compose.dialog.UtComposeDialog
import io.github.toyota32k.compose.dialog.UtComposeTaskViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * キャンセルボタン付きのプログレスダイアログ
 */
class ProgressDialog : UtComposeDialog() {
    /**
     * Worker（バックグラウンドスレッド）とダイアログ（メインスレッド）の両方から使う。
     */
    class ProgressViewModel : UtComposeTaskViewModel() {
        val message = MutableStateFlow("")
        val progress = MutableStateFlow(0)
        val progressText = MutableStateFlow("")
        val completed = MutableStateFlow(false)

        private val closeRequested = MutableStateFlow(false)
        private var cancelRequested = false
        private var cancelCallback: (() -> Unit)? = null

        fun setProgress(current: Long, total: Long): Int {
            val percent = if (total <= 0L) 0 else (current * 100L / total).toInt().coerceIn(0, 100)
            progress.value = percent
            progressText.value = "$percent %"
            return percent
        }

        /** 処理が終わったことを表示する（ボタンが Close に変わる） */
        fun complete() {
            setProgress(100, 100)
            completed.value = true
        }

        /** complete() のあと、Close ボタンが押されるのを待つ */
        suspend fun awaitClose() {
            closeRequested.first { it }
        }

        /**
         * キャンセルボタンが押されたときに呼ばれる関数を登録する。fn はメインスレッドで呼ばれる。
         * 登録する前にボタンが押されていたら、すぐに呼ぶ。
         */
        fun onCancel(fn: () -> Unit) {
            val requested = synchronized(this) {
                cancelCallback = fn
                cancelRequested
            }
            if (requested) fn()
        }

        /** ダイアログのボタンが押された */
        internal fun onButtonClick() {
            if (completed.value) {
                closeRequested.value = true
            } else {
                synchronized(this) {
                    cancelRequested = true
                    cancelCallback
                }?.invoke()
            }
        }
    }

    init {
        gravityOption = GravityOption.CENTER
        noHeader = true
        noFooter = true
        widthOption = WidthOption.LIMIT(400)
        heightOption = HeightOption.COMPACT
        cancellable = false
    }

    @Composable
    override fun Content() {
        val vm = viewModel<ProgressViewModel>()
        val message = vm.message.collectAsState().value
        val progress = vm.progress.collectAsState().value
        val progressText = vm.progressText.collectAsState().value
        val completed = vm.completed.collectAsState().value

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(message, style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            Text(progressText, Modifier.align(Alignment.CenterHorizontally), style = MaterialTheme.typography.titleMedium)
            Button(onClick = vm::onButtonClick, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(if (completed) R.string.close else R.string.cancel))
            }
        }
    }
}
