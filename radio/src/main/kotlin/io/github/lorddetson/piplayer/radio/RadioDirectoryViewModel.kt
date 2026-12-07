package io.github.lorddetson.piplayer.radio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class RadioDirectoryState(
    val results: RadioCatalogResults? = null,
    val failedQuery: RadioStationQuery? = null,
    val searching: Boolean = false,
)

internal class RadioDirectoryViewModel(
    private val search: suspend (RadioStationQuery) -> RadioStationPage,
) : ViewModel() {
    private val mutableState = MutableStateFlow(RadioDirectoryState())
    val state: StateFlow<RadioDirectoryState> = mutableState.asStateFlow()

    fun submit(query: RadioStationQuery) {
        requestPage(query, RadioCatalogResults(query))
    }

    fun loadMore() {
        val current = state.value
        if (current.failedQuery != null) return
        val results = current.results ?: return
        val next = results.nextQuery() ?: return
        requestPage(next, results)
    }

    fun retry() {
        val current = state.value
        val query = current.failedQuery ?: return
        val results = current.results ?: return
        requestPage(query, results)
    }

    private fun requestPage(query: RadioStationQuery, results: RadioCatalogResults) {
        if (state.value.searching) return
        mutableState.value = RadioDirectoryState(results = results, searching = true)
        viewModelScope.launch {
            mutableState.value = try {
                RadioDirectoryState(results = results.append(search(query)))
            } catch (_: IOException) {
                RadioDirectoryState(results = results, failedQuery = query)
            }
        }
    }
}
