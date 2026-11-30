package dev.stremtv.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.stremtv.data.CatalogRow
import dev.stremtv.data.LibraryItem
import dev.stremtv.data.MetaPreview
import dev.stremtv.data.Repository
import dev.stremtv.data.info
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class AppViewModel(val repo: Repository) : ViewModel() {

    enum class Boot { Loading, NeedsLogin, Ready }

    private val _boot = MutableStateFlow(Boot.Loading)
    val boot: StateFlow<Boot> = _boot

    private val _rows = MutableStateFlow<List<CatalogRow>>(emptyList())
    val rows: StateFlow<List<CatalogRow>> = _rows

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    val library get() = repo.library

    private var homeJob: Job? = null

    init {
        viewModelScope.launch {
            repo.restore()
            if (repo.isLoggedIn) {
                _boot.value = Boot.Ready
                loadHome()
                repo.refreshAccount() // background sync; Continue Watching + addon changes appear when it lands
                loadHome()
            } else {
                _boot.value = Boot.NeedsLogin
            }
        }
    }

    fun login(email: String, password: String) = viewModelScope.launch {
        _busy.value = true; _error.value = null
        runCatching { repo.login(email, password) }
            .onSuccess { _boot.value = Boot.Ready; loadHome() }
            .onFailure { _error.value = it.message ?: "Login failed" }
        _busy.value = false
    }

    fun skipLogin() { _boot.value = Boot.Ready; loadHome() }

    fun logout() = viewModelScope.launch {
        repo.logout(); _rows.value = emptyList(); _boot.value = Boot.NeedsLogin
    }

    fun loadHome() {
        homeJob?.cancel()
        _rows.value = emptyList()
        homeJob = viewModelScope.launch {
            repo.homeRows().collect { row -> _rows.value = _rows.value + row }
        }
    }

    suspend fun search(q: String) = repo.search(q)

    fun saveProgress(meta: MetaPreview, videoId: String?, pos: Long, dur: Long, videoOrder: List<String> = emptyList()) {
        viewModelScope.launch { repo.saveProgress(meta, videoId, pos, dur, videoOrder) }
    }

    /** Resolve the best stream for the next episode, preferring the same addon and quality as the current one. */
    suspend fun nextRequest(req: PlayRequest, v: dev.stremtv.data.Video): PlayRequest? {
        val list = repo.streams(req.meta.type, v.id)
        val pick = dev.stremtv.data.pickBest(list, req.streamAddon, req.streamRes)
            ?: dev.stremtv.data.sortStreams(list, req.streamAddon, req.streamRes).firstOrNull() ?: return null
        val st = pick.second
        val title = "${req.meta.name} — S${v.season}:E${v.episode} ${v.label}"
        return PlayRequest(
            req.meta, v.id, title, st.url, 0L, st.infoHash, st.fileIdx,
            st.sources.filter { it.startsWith("tracker:") }.map { it.removePrefix("tracker:") },
            req.episodes, pick.first, st.info().res, req.videoOrder,
        )
    }

    fun libraryItem(id: String): LibraryItem? = repo.library.value.firstOrNull { it.id == id }

    companion object {
        fun factory(repo: Repository) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(repo) as T
        }
    }
}
