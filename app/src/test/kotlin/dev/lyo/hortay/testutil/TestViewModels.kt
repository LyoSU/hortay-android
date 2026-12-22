package dev.lyo.hortay.testutil

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout

/** The screens' ViewModels of one test; [clear] is what popping the screen does. */
internal class TestViewModels {
    private val store = ViewModelStore()
    private val scopes = mutableListOf<Job>()

    fun <T : ViewModel> own(viewModel: T): T = viewModel.also {
        scopes += it.viewModelScope.coroutineContext.job
        store.put("vm-${scopes.size}", it)
    }

    fun clear() = store.clear()

    /** A flow running on another thread may still be on its way back to Main when the scope is cancelled. */
    fun clearAndJoin() {
        clear()
        runBlocking { withTimeout(5_000) { scopes.joinAll() } }
    }
}

/**
 * Runs [block] with `Dispatchers.Main` (what `viewModelScope` uses) replaced by [main]. The
 * block's ViewModels are cleared and finished before Main is reset, so nothing outlives the test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal inline fun withMain(main: CoroutineDispatcher, block: (TestViewModels) -> Unit) {
    Dispatchers.setMain(main)
    val viewModels = TestViewModels()
    try {
        block(viewModels)
    } finally {
        try {
            viewModels.clearAndJoin()
        } finally {
            Dispatchers.resetMain()
        }
    }
}
