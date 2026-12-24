package io.github.toyota32k.worker.sample

import android.Manifest
import android.app.Application
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import io.github.toyota32k.compose.dialog.UtComposeDialog
import io.github.toyota32k.compose.dialog.UtComposeDialogHost
import io.github.toyota32k.compose.dialog.UtComposeTask
import io.github.toyota32k.compose.dialog.requestPermission
import io.github.toyota32k.utils.worker.InProcForegroundWorker.Companion.inProcForegroundWorker
import io.github.toyota32k.utils.worker.InProcWorker.Companion.inProcWorker
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    class MainViewModel(application: Application): AndroidViewModel(application) {
        companion object {
            // InProc の 2 つのデモは同じ名前にして、同時に実行されないようにする
            private const val IN_PROC_TASK = "inProcWorkerDemo"
        }
        val durationText = MutableStateFlow("60")
        private val duration: Long get() = (durationText.value.toLongOrNull() ?: 60L).coerceAtLeast(1L)

        fun inProcWorkerDemo() {
            UtComposeTask.launch(IN_PROC_TASK) {
                withProgressDialog("InProcWorker") { vm ->
                    inProcWorker(getApplication()) {
                        runDemoWork(vm, duration)
                    }
                }
            }
        }

        fun inProcForegroundWorkerDemo() {
            UtComposeTask.launch(IN_PROC_TASK) {
                requestNotificationPermission()
                withProgressDialog("InProcForegroundWorker") { vm ->
                    inProcForegroundWorker(getApplication(), "Foreground Worker", "Processing...", uploading = false) { sink ->
                        runDemoWork(vm, duration) { completed, percent -> sink.progress(completed, percent) }
                    }
                }
            }
        }

        fun utTaskWorkerDemo() {
            DemoWorker.start(getApplication(), false, duration)
        }

        fun utTaskWorkerInFgDemo() {
            UtComposeTask.launch("startForegroundDemo") {
                requestNotificationPermission()
                DemoWorker.start(getApplication(), true, duration)
            }
        }

        /**
         * 通知の権限を要求する。拒否されても、NotificationProcessor.permissionOption に従って続行する。
         */
        private suspend fun UtComposeTask.requestNotificationPermission() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestPermission(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        /**
         * プログレスダイアログを表示しながら work を実行する。
         * @param work true を返したら（最後まで終わったら）、Close ボタンが押されるのを待って閉じる。
         */
        private suspend fun UtComposeTask.withProgressDialog(message: String, work: suspend (ProgressDialog.ProgressViewModel) -> Boolean) = coroutineScope {
            val vm = createViewModel<ProgressDialog.ProgressViewModel>()
            vm.message.value = message
            val dialog = ProgressDialog()
            launch { showDialog(dialog) }
            try {
                if (work(vm)) {
                    vm.awaitClose()
                }
            } finally {
                dialog.complete(UtComposeDialog.Status.NEGATIVE)
            }
        }
    }

    private val viewModel by viewModels<MainViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface {
                    // Worker（UtTaskWorker）やタスクが表示するダイアログは、このホストが描く
                    UtComposeDialogHost {
                        MainScreen(viewModel)
                    }
                }
            }
        }
    }
}

@Composable
private fun MainScreen(viewModel: MainActivity.MainViewModel) {
    val duration = viewModel.durationText.collectAsState().value
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OutlinedTextField(
            value = duration,
            onValueChange = { text -> viewModel.durationText.value = text.filter { it in '0'..'9' } },
            label = { Text(stringResource(R.string.duration_title)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(30.dp))
        DemoButton(stringResource(R.string.in_proc_worker_demo), viewModel::inProcWorkerDemo)
        DemoButton(stringResource(R.string.in_proc_fg_worker_demo), viewModel::inProcForegroundWorkerDemo)
        DemoButton(stringResource(R.string.ut_task_worker_demo), viewModel::utTaskWorkerDemo)
        DemoButton(stringResource(R.string.ut_task_worker_fg_demo), viewModel::utTaskWorkerInFgDemo)
    }
}

@Composable
private fun DemoButton(label: String, onClick: () -> Unit) {
    Button(onClick, Modifier.width(300.dp)) { Text(label) }
}
