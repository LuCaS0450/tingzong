package cn.musicpilgrimage.app

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.musicpilgrimage.app.data.MusicFavorites
import cn.musicpilgrimage.app.data.RemovedMusicFavorite
import cn.musicpilgrimage.app.performance.LibraryDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class MusicFavoriteUndo(val token: Long, val label: String)

class MusicSpaceViewModel(private val app: Application) : AndroidViewModel(app) {
    private val services = (app as PilgrimageApplication).services
    private val store = services.library.favorites
    private val favoriteFailureEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    internal val favoriteFailures = favoriteFailureEvents.asSharedFlow()
    private val favoriteMutex = Mutex()
    private fun ownerKey() = services.userId.value?.let { "user:$it" } ?: LibraryDatabase.guestOwner(app)
    private suspend fun readFavoritesAsync(owner: String = ownerKey()) = withContext(Dispatchers.IO) { store.read(owner) }
    val catalog = services.musicCatalogue
    private val favoriteState = MutableStateFlow(MusicFavorites(emptyList(), emptyList()))
    val favorites = favoriteState.asStateFlow()
    private val undoState = MutableStateFlow<MusicFavoriteUndo?>(null)
    val undo = undoState.asStateFlow()
    private var removed: RemovedMusicFavorite? = null
    private var sequence = 0L
    init {
        viewModelScope.launch {
            services.catalogReady.first { it }
            try { services.repositories.catalog.refresh(force = false) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* Keep the bundled reviewed catalog when offline. */ }
        }
        viewModelScope.launch {
            services.userId.collect {
                favoriteMutex.withLock {
                    val refreshed = readFavoritesAsync()
                    favoriteState.value = refreshed
                    removed = null
                    undoState.value = null
                }
            }
        }
        viewModelScope.launch {
            services.library.changes.collect {
                favoriteMutex.withLock {
                    favoriteState.value = readFavoritesAsync()
                }
            }
        }
    }
    /** The local commit completes first; the shared library schedules an owner-scoped worker. */
    fun toggleFavorite(id: String, release: Boolean = false) {
        viewModelScope.launch {
            favoriteMutex.withLock {
                val owner = ownerKey()
                val updated = try {
                    withContext(Dispatchers.IO) {
                        val current = store.read(owner)
                        val selected = if (release) current.releases else current.songs
                        if (id in selected) store.remove(owner, id, release) else store.add(owner, id, release)
                        store.read(owner)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (e: Exception) {
                    reportFavoriteFailure(e)
                    return@withLock
                }
                removed = null
                undoState.value = null
                favoriteState.value = updated
            }
        }
    }
    fun removeFavorite(id: String, release: Boolean) {
        viewModelScope.launch {
            favoriteMutex.withLock {
                val owner = ownerKey()
                val result = try {
                    withContext(Dispatchers.IO) {
                        val removal = store.remove(owner, id, release) ?: return@withContext null
                        removal to store.read(owner)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (e: Exception) {
                    reportFavoriteFailure(e)
                    return@withLock
                } ?: return@withLock
                removed = result.first
                favoriteState.value = result.second
                undoState.value = MusicFavoriteUndo(++sequence, if (release) "已取消专辑收藏" else "已取消歌曲收藏")
            }
        }
    }
    fun undoRemoval(token: Long) {
        viewModelScope.launch {
            favoriteMutex.withLock {
                if (undoState.value?.token != token) return@withLock
                val target = removed ?: run { dismissUndoLocked(token); return@withLock }
                val owner = ownerKey()
                val updated = try {
                    withContext(Dispatchers.IO) {
                        store.undo(owner, target)
                        store.read(owner)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (e: Exception) {
                    reportFavoriteFailure(e)
                    return@withLock
                }
                favoriteState.value = updated
                dismissUndoLocked(token)
            }
        }
    }
    fun dismissUndo(token: Long) {
        dismissUndoLocked(token)
    }
    private fun dismissUndoLocked(token: Long) {
        if (undoState.value?.token == token) {
            undoState.value = null
            removed = null
        }
    }

    private fun reportFavoriteFailure(error: Exception) {
        Log.w("MusicFavorites", "Unable to save the change", error)
        favoriteFailureEvents.tryEmit(Unit)
    }
}
