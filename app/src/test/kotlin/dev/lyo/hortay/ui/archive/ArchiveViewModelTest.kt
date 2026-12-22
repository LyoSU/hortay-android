package dev.lyo.hortay.ui.archive

import dev.lyo.hortay.data.archive.ArchiveEntry
import dev.lyo.hortay.data.archive.ArchiveRepository
import dev.lyo.hortay.data.archive.ArchiveSettings
import dev.lyo.hortay.data.archive.ChatRef
import dev.lyo.hortay.data.archive.ContentBlobCodec
import dev.lyo.hortay.data.archive.countMessages
import dev.lyo.hortay.data.archive.insertRawVersion
import dev.lyo.hortay.data.archive.newArchiveDb
import dev.lyo.hortay.data.archive.testMeta
import dev.lyo.hortay.testutil.TestViewModels
import dev.lyo.hortay.testutil.withMain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** [ArchiveViewModel]'s removals: hidden at once, final only when committed or the screen closes. */
class ArchiveViewModelTest {

    private val chat = ChatRef.tdlib(42)
    private val db = newArchiveDb()
    private val settings = MutableStateFlow(ArchiveSettings(enabled = true))
    private val repo = ArchiveRepository(db, settings, clock = { 0L })

    private fun edited(key: String) {
        for (at in listOf(100L, 200L)) {
            val blob = ContentBlobCodec.encode(testMeta("$key at $at"))
            db.insertRawVersion(chat, key, blob, ContentBlobCodec.hash(blob), at, textPreview = "$key at $at")
        }
    }

    private fun test(block: suspend CoroutineScope.(ArchiveViewModel, TestViewModels) -> Unit) {
        edited("1")
        edited("2")
        withMain(Dispatchers.Unconfined) { store ->
            runBlocking { block(store.own(ArchiveViewModel(repo, settings)), store) }
        }
    }

    private suspend fun ArchiveViewModel.awaitKeys(vararg keys: String): List<ArchiveEntry> = withTimeout(5_000) {
        state.first { it != null && it.entries().map(ArchiveEntry::messageKey).toSet() == keys.toSet() }!!.entries()
    }

    private fun ArchiveListState.entries() = items.filterIsInstance<ArchiveListItem.Entry>().map { it.entry }

    private suspend fun awaitStored(messages: Long) = withTimeout(5_000) {
        while (db.countMessages() != messages) delay(5)
    }

    @Test
    fun `a staged removal hides the entry but keeps it stored, and undo brings it back`() = test { vm, _ ->
        val entry = vm.awaitKeys("1", "2").single { it.messageKey == "1" }

        vm.stageRemove(entry)
        vm.awaitKeys("2")
        assertEquals(2L, db.countMessages())

        vm.undoRemove(entry)
        vm.awaitKeys("1", "2")
        vm.commitRemove(entry)
        delay(50)
        assertEquals(2L, db.countMessages(), "an undone removal has nothing to commit")
    }

    @Test
    fun `a committed removal deletes only that entry`() = test { vm, _ ->
        val entry = vm.awaitKeys("1", "2").single { it.messageKey == "1" }
        vm.stageRemove(entry)
        vm.commitRemove(entry)
        awaitStored(1)
        vm.undoRemove(entry)
        assertEquals("2", vm.awaitKeys("2").single().messageKey)
    }

    @Test
    fun `closing the screen commits what is still pending`() = test { vm, store ->
        vm.stageRemove(vm.awaitKeys("1", "2").single { it.messageKey == "2" })
        store.clear()
        awaitStored(1)
    }
}
