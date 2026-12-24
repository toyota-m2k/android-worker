package io.github.toyota32k.utils.worker

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.work.Data
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.ProgressUpdater
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.SerialExecutor
import androidx.work.impl.utils.taskexecutor.TaskExecutor
import io.github.toyota32k.compose.dialog.UtComposeDialog
import io.github.toyota32k.compose.dialog.UtComposeTask
import io.github.toyota32k.compose.dialog.UtComposeTaskManager
import io.github.toyota32k.compose.dialog.UtComposeTaskViewModel
import io.github.toyota32k.compose.dialog.UtTaskBusyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.Executor

/**
 * showModelessDialog() とタスク関数のテスト
 * 単体テストには UtComposeDialogHost がないので、すべて「表示先（ホスト）がない」状態での動作になる。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelessDialogTest {
    companion object {
        const val TASK = "modeless"
    }
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        UtComposeTaskManager.cancel(TASK)
        Dispatchers.resetMain()
    }

    class TestDialog : UtComposeDialog() {
        /** showDialog() に渡されたか */
        val shown:Boolean get() = runCatching { owner }.isSuccess
        @Composable
        override fun Content() {}
    }

    class TestViewModel : ViewModel() {
        var cleared = false
        override fun onCleared() { cleared = true }
    }
    class TaskViewModel : UtComposeTaskViewModel()
    class BrokenViewModel : ViewModel() {
        init { throw IllegalArgumentException("broken") }
    }

    /** protected なメソッドを、本物の UtTaskWorker 経由で呼び出すための Worker */
    class TestWorker(private val body:suspend TestWorker.()->Unit = {}) : UtTaskWorker(ContextWrapper(null), workerParameters()) {
        val dialogs = mutableListOf<TestDialog>()
        lateinit var vm:TestViewModel

        override suspend fun doWork(): Result {
            body()
            return succeeded()
        }
        suspend fun show(prepare:()->UtComposeDialog = { TestDialog().also { dialogs.add(it) } }) =
            showModelessDialog<TestViewModel>(TASK, prepare)?.also { vm = it.viewModel }
        suspend fun showTaskViewModel() = showModelessDialog<TaskViewModel>(TASK) { TestDialog() }
        suspend fun showBroken() = showModelessDialog<BrokenViewModel>(TASK) { TestDialog() }
        suspend fun awaitCatching(block:suspend UtComposeTask.()->Unit) = awaitTaskCatching(TASK, block)
        suspend fun await(block:suspend UtComposeTask.()->Unit) = awaitTask(TASK, block)
        suspend fun <T> awaitResult(block:suspend UtComposeTask.()->T) = awaitTaskResult(TASK, block)
        suspend fun <T> safeAwait(def:T, block:suspend UtComposeTask.()->T) = safeAwaitTaskResult(def, TASK, block)
    }

    private fun running() = UtComposeTaskManager.isRunning(TASK)

    /** すべて閉じて、何も残っていないこと */
    private fun assertAllClosed(worker:TestWorker) {
        assertFalse("task is still running", running())
        assertTrue("view model is not cleared", worker.vm.cleared)
        assertTrue("dialog remains", worker.dialogs.all { !it.shown || it.status.finished })
    }

    // region 閉じる

    @Test
    fun closedOnSuccess() = runTest(dispatcher) {
        val worker = TestWorker {
            show()!!.executeOn { vm ->
                assertSame(this.vm, vm)
                assertTrue(running())
                assertTrue(dialogs.single().shown)
                assertFalse(dialogs.single().status.finished)
                assertFalse(vm.cleared)
            }
        }
        worker.doWork()
        assertAllClosed(worker)
        assertEquals(UtComposeDialog.Status.NEGATIVE, worker.dialogs.single().status)
    }

    @Test
    fun closedOnException() = runTest(dispatcher) {
        val worker = TestWorker { show()!!.executeOn { throw IllegalStateException("boom") } }
        try {
            worker.doWork()
            fail("exception expected")
        } catch (e:IllegalStateException) {
            assertEquals("boom", e.message)
        }
        assertAllClosed(worker)
    }

    @Test
    fun closedOnCancel() = runTest(dispatcher) {
        val worker = TestWorker { show()!!.executeOn { awaitCancellation() } }
        val job = launch { worker.doWork() }
        assertTrue(running())
        job.cancelAndJoin()
        assertAllClosed(worker)
    }

    /** showModelessDialog() から戻る前にキャンセルされた場合、呼び出し元は close() できない */
    @Test
    fun closedWhenCancelledBeforeReturning() {
        val main = StandardTestDispatcher()
        Dispatchers.setMain(main)
        TestScope(main).runTest {
            val worker = TestWorker { show()!!.executeOn { awaitCancellation() } }
            repeat(6) { steps ->
                val job = launch(StandardTestDispatcher(testScheduler, "worker")) { worker.doWork() }
                repeat(steps) { runOne() }
                job.cancelAndJoin()
                testScheduler.advanceUntilIdle()
                assertFalse("steps=$steps", running())
                assertTrue("steps=$steps", worker.dialogs.all { !it.shown || it.status.finished })
            }
        }
    }
    private suspend fun runOne() = kotlinx.coroutines.yield()

    @Test
    fun closeIsIdempotentAndKeepsFirstStatus() = runTest(dispatcher) {
        val worker = TestWorker()
        val modeless = worker.show()!!
        modeless.close(true)
        modeless.close(false)
        modeless.close()
        assertEquals(UtComposeDialog.Status.POSITIVE, worker.dialogs.single().status)
        assertAllClosed(worker)
        // 閉じたあとに同じ名前で開いたものには影響しない
        val next = worker.show()!!
        modeless.close()
        assertTrue(running())
        next.close()
        assertAllClosed(worker)
    }

    /** ダイアログを作っている最中に close() された（作る前〜表示する直前） */
    @Test
    fun closeBeforeShowing() = runTest(dispatcher) {
        val worker = TestWorker()
        val modeless = ModelessDialog<TestViewModel>(TASK)
        val dialog = TestDialog()
        assertTrue(modeless.open(TestViewModel::class.java) { modeless.close(); dialog })
        worker.vm = modeless.viewModel
        assertFalse(dialog.shown)
        assertAllClosed(worker)
    }

    /** タスクが動き始める前に close() された */
    @Test
    fun closeBeforeCreatingDialog() = runTest(dispatcher) {
        val worker = TestWorker()
        val modeless = ModelessDialog<TestViewModel>(TASK)
        modeless.close()
        assertTrue(modeless.open(TestViewModel::class.java) { fail("must not be called"); TestDialog() })
        worker.vm = modeless.viewModel
        assertAllClosed(worker)
    }

    // endregion

    // region 重複・ホストなし

    @Test
    fun nullWhenSameNameIsRunning() = runTest(dispatcher) {
        val first = TestWorker()
        val second = TestWorker()
        val modeless = first.show()!!
        assertNull(second.show())
        assertTrue(second.dialogs.isEmpty())
        // 先に動いているほうは影響を受けない
        assertTrue(running())
        assertFalse(first.dialogs.single().status.finished)
        modeless.close()
        assertAllClosed(first)
        second.show()!!.close()
        assertAllClosed(second)
    }

    @Test
    fun onlyOneSucceedsWhenCalledConcurrently() = runTest(dispatcher) {
        val workers = List(20) { TestWorker() }
        val results = workers.map { async(Dispatchers.Default) { it.show() } }.map { it.await() }
        assertEquals(1, results.count { it != null })
        results.filterNotNull().single().close()
    }

    @Test
    fun workProceedsWithoutHost() = runTest(dispatcher) {
        var count = 0
        val worker = TestWorker {
            show()!!.executeOn { repeat(5) { kotlinx.coroutines.delay(1000); count++ } }
        }
        worker.doWork()
        assertEquals(5, count)
        assertAllClosed(worker)
    }

    // endregion

    // region 開き直し・ViewModel

    @Test
    fun reopenedWhileKeepModelessDialog() = runTest(dispatcher) {
        val worker = TestWorker()
        val modeless = worker.show()!!
        worker.dialogs[0].complete(UtComposeDialog.Status.NEGATIVE)
        testScheduler.runCurrent()
        assertEquals(2, worker.dialogs.size)
        assertNotSame(worker.dialogs[0], worker.dialogs[1])
        assertTrue(worker.dialogs[1].shown)
        assertFalse(worker.vm.cleared)
        modeless.close()
        testScheduler.runCurrent()
        assertEquals(2, worker.dialogs.size)
        assertAllClosed(worker)
    }

    @Test
    fun viewModelSurvivesAfterDialogDismissed() = runTest(dispatcher) {
        val worker = TestWorker()
        val modeless = worker.show()!!
        modeless.keepModelessDialog = false
        worker.dialogs[0].complete(UtComposeDialog.Status.NEGATIVE)
        testScheduler.runCurrent()
        assertEquals(1, worker.dialogs.size)
        assertFalse(worker.vm.cleared)
        assertTrue(running())
        modeless.close()
        assertAllClosed(worker)
    }

    /** ダイアログの作成に失敗しても（同じインスタンスの使い回しを含む）、処理は続けられる */
    @Test
    fun workProceedsWhenDialogCannotBeShown() = runTest(dispatcher) {
        val worker = TestWorker()
        val modeless = worker.show { throw IllegalStateException("no dialog") }!!
        assertFalse(worker.vm.cleared)
        modeless.close()
        assertAllClosed(worker)

        val same = TestDialog()
        val modeless2 = worker.show { same }!!
        same.complete(UtComposeDialog.Status.NEGATIVE)
        testScheduler.runCurrent()
        assertFalse(worker.vm.cleared)
        modeless2.close()
        assertAllClosed(worker)
    }

    @Test
    fun taskViewModelIsAttached() = runTest(dispatcher) {
        val modeless = TestWorker().showTaskViewModel()!!
        assertEquals(TASK, modeless.viewModel.task.name)
        modeless.close()
        assertFalse(running())
    }

    /** ViewModel を作れないときは、待ち続けずに例外をスローする */
    @Test
    fun throwsWhenViewModelCannotBeCreated() = runTest(dispatcher) {
        val e = runCatching { TestWorker().showBroken() }.exceptionOrNull()
        assertNotNull(e)
        assertFalse(running())
    }

    // endregion

    // region タスク関数

    @Test
    fun awaitFunctionsReturnOrThrow() = runTest(dispatcher) {
        val w = TestWorker()
        assertEquals(1, w.awaitResult { 1 })
        assertEquals(1, w.safeAwait(9) { 1 })
        assertEquals(9, w.safeAwait(9) { throw IllegalStateException("x") })
        w.awaitCatching { throw IllegalStateException("x") }
        assertTrue(runCatching { w.await { throw IllegalArgumentException("x") } }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun awaitFunctionsWhenBusy() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val job = UtComposeTask.launch(TASK) { gate.await() }
        val w = TestWorker()
        assertTrue(runCatching { w.await { } }.exceptionOrNull() is UtTaskBusyException)
        w.awaitCatching { fail("must not run") }     // 実行中のタスクを待たずに戻る
        assertEquals(9, w.safeAwait(9) { 1 })
        gate.complete(Unit)
        job.join()
    }

    @Test
    fun callerCancellationIsNotSwallowed() = runTest(dispatcher) {
        val blocks = listOf<suspend TestWorker.()->Unit>(
            { awaitCatching { awaitCancellation() } },
            { safeAwait(9) { awaitCancellation() } },
        )
        for (block in blocks) {
            var error:Throwable? = null
            val job = launch { try { TestWorker().block() } catch (e:Throwable) { error = e; throw e } }
            job.cancelAndJoin()
            assertTrue(error is CancellationException)
            UtComposeTaskManager.cancel(TASK)
        }
        // タスク側のキャンセルは、呼び出し元のキャンセルではない
        assertEquals(9, TestWorker().safeAwait(9) { throw CancellationException("task") })
    }

    // endregion
}

@Suppress("UNCHECKED_CAST")
private inline fun <reified T> stub(crossinline fn:(String)->Any? = { null }):T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> fn(method.name) } as T

private fun workerParameters():WorkerParameters {
    val direct = Executor { it.run() }
    val serial = object : SerialExecutor {
        override fun execute(command: Runnable) = command.run()
        override fun hasPendingTasks() = false
    }
    val taskExecutor = stub<TaskExecutor> { if (it == "getSerialTaskExecutor") serial else direct }
    val factory = object : WorkerFactory() {
        override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = null
    }
    return WorkerParameters(
        UUID.randomUUID(), Data.EMPTY, emptyList(), WorkerParameters.RuntimeExtras(), 0, 0,
        direct, Dispatchers.Unconfined, taskExecutor, factory,
        stub<ProgressUpdater>(), stub<ForegroundUpdater>())
}
