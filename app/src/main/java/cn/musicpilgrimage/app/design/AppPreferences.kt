package cn.musicpilgrimage.app.design

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal val Context.appPreferenceStore by preferencesDataStore(name = "tingzong-preferences")
internal data class AppPreferencesState(
    val muted: Boolean = false,
    val reducedMotion: Boolean = false,
)
internal class AppPreferences(context: Context) {
    private val store = context.applicationContext.appPreferenceStore
    private val mutedKey = booleanPreferencesKey("muted")
    private val motionKey = booleanPreferencesKey("reduced_motion")
    val changes = store.data.map {
        AppPreferencesState(
            muted = it[mutedKey] ?: false,
            reducedMotion = it[motionKey] ?: false,
        )
    }
    suspend fun read(): AppPreferencesState = changes.first()
    suspend fun set(value: AppPreferencesState) {
        store.edit {
            it[mutedKey] = value.muted
            it[motionKey] = value.reducedMotion
        }
    }
    suspend fun setMuted(value:Boolean){store.edit{it[mutedKey]=value}}
    suspend fun setReducedMotion(value:Boolean){store.edit{it[motionKey]=value}}
}
