package io.github.lorddetson.piplayer.radio

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RadioDirectoryViewModelTest {
    private val query = RadioStationQuery("Local jazz", "BY", "Belarusian", "jazz", limit = 2)
    private val first = station(1)
    private val second = station(2)

    @Test
    fun `opening the directory and unavailable page actions do not request stations`() = directoryTest {
        open().loadMore()
        open().retry()
        advanceUntilIdle()

        assertTrue(calls.isEmpty())
        assertEquals(RadioDirectoryState(), open().state.value)
    }

    @Test
    fun `a recreated owner observes the same request and cannot start another one`() = directoryTest {
        val response = enqueueResponse()
        val before = open()
        before.submit(query)
        runCurrent()
        assertEquals(listOf(query), calls)
        assertTrue(before.state.value.searching)

        val after = open()
        assertSame(before, after)
        after.submit(query.copy(name = "Other search"))
        after.loadMore()
        after.retry()
        runCurrent()
        assertEquals(listOf(query), calls)
        assertTrue(after.state.value.searching)

        response.complete(RadioStationPage(listOf(first), nextOffset = 2))
        advanceUntilIdle()
        assertEquals(listOf(first), after.state.value.results?.stations)
        assertEquals(query.copy(offset = 2), after.state.value.results?.nextQuery())
        assertFalse(after.state.value.searching)
        assertEquals(listOf(query), calls)
    }

    @Test
    fun `a failed next page survives reopening and retry uses its exact filters and offset`() = directoryTest {
        enqueueResponse().complete(RadioStationPage(listOf(first), nextOffset = 2))
        val model = open()
        model.submit(query)
        advanceUntilIdle()

        enqueueResponse().completeExceptionally(IOException("Directory unavailable"))
        model.loadMore()
        advanceUntilIdle()

        val after = open()
        val next = query.copy(offset = 2)
        assertEquals(next, after.state.value.failedQuery)
        assertEquals(listOf(first), after.state.value.results?.stations)
        assertFalse(after.state.value.searching)
        after.loadMore()
        runCurrent()
        assertEquals(listOf(query, next), calls)

        val updatedFirst = first.copy(name = "Updated station")
        enqueueResponse().complete(RadioStationPage(listOf(updatedFirst, second), nextOffset = null))
        after.retry()
        advanceUntilIdle()
        assertEquals(listOf(query, next, next), calls)
        assertEquals(listOf(updatedFirst, second), after.state.value.results?.stations)
        assertNull(after.state.value.failedQuery)
        assertNull(after.state.value.results?.nextQuery())
        assertFalse(after.state.value.searching)
    }

    @Test
    fun `submitting a different search clears old results and any page failure`() = directoryTest {
        enqueueResponse().complete(RadioStationPage(listOf(first), nextOffset = 2))
        val model = open()
        model.submit(query)
        advanceUntilIdle()
        enqueueResponse().completeExceptionally(IOException("Directory unavailable"))
        model.loadMore()
        advanceUntilIdle()

        val newQuery = query.copy(name = "Other station", countryCode = "GB", language = "", tag = "")
        val response = enqueueResponse()
        model.submit(newQuery)
        runCurrent()
        assertEquals(RadioCatalogResults(newQuery), model.state.value.results)
        assertNull(model.state.value.failedQuery)
        assertTrue(model.state.value.searching)

        response.complete(RadioStationPage(listOf(second), nextOffset = null))
        advanceUntilIdle()
        assertEquals(listOf(second), model.state.value.results?.stations)
        assertEquals(listOf(query, query.copy(offset = 2), newQuery), calls)
    }

    @Test
    fun `a failed first page can be retried without losing the submitted query`() = directoryTest {
        enqueueResponse().completeExceptionally(IOException("Directory unavailable"))
        val model = open()
        model.submit(query)
        advanceUntilIdle()
        assertEquals(query, model.state.value.failedQuery)
        assertEquals(RadioCatalogResults(query), model.state.value.results)

        enqueueResponse().complete(RadioStationPage(emptyList(), nextOffset = null))
        model.retry()
        advanceUntilIdle()
        assertEquals(listOf(query, query), calls)
        assertEquals(RadioCatalogResults(query), model.state.value.results)
        assertNull(model.state.value.failedQuery)
        assertFalse(model.state.value.searching)
    }

    private fun directoryTest(block: suspend Fixture.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fixture = Fixture(this)
        try {
            fixture.block()
        } finally {
            fixture.store.clear()
            Dispatchers.resetMain()
        }
    }

    private class Fixture(private val scope: TestScope) {
        val store = ViewModelStore()
        val calls = mutableListOf<RadioStationQuery>()
        private val responses = ArrayDeque<CompletableDeferred<RadioStationPage>>()
        private val factory = viewModelFactory {
            initializer {
                RadioDirectoryViewModel { query ->
                    calls += query
                    responses.removeFirst().await()
                }
            }
        }

        fun enqueueResponse() = CompletableDeferred<RadioStationPage>().also(responses::addLast)

        fun open(): RadioDirectoryViewModel = ViewModelProvider.create(store, factory)[RadioDirectoryViewModel::class]

        fun runCurrent() = scope.runCurrent()

        fun advanceUntilIdle() = scope.advanceUntilIdle()
    }

    private fun station(id: Long) = DirectoryRadioStation(
        UUID(0, id), "Station $id", "https://station.example/$id".toHttpUrl(), "", emptyList(), emptyList(),
    )
}
