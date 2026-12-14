package dev.claudio.explore.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.claudio.explore.domain.ProtectionMode
import dev.claudio.explore.domain.ViewOptions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Which sides the merged tree shows. */
enum class TreeSides(val label: String) { BOTH("both"), INTERNAL("internal"), SD("sd") }

data class ExploreSettings(
    /** ARGB. */
    val internalColor: Long = DEFAULT_INTERNAL,
    val sdColor: Long = DEFAULT_SD,
    val sides: TreeSides = TreeSides.BOTH,
    /** The default view of every folder without its own options. */
    val global: ViewOptions = ViewOptions(),
    val showRecent: Boolean = true,
    val showVault: Boolean = true,
    val showTrash: Boolean = true,
    val protection: ProtectionMode = ProtectionMode.BLOCK,
    val verifyCopies: Boolean = true,
    val thumbCacheMb: Int = 200,
    val gridColumns: Int = 3,
    val pinsSeeded: Boolean = false,
) {
    companion object {
        const val DEFAULT_INTERNAL = 0xFF2E6BFF
        const val DEFAULT_SD = 0xFFFF2BD6
    }
}

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.dataStore

    private object Keys {
        val internal = longPreferencesKey("internal_color")
        val sd = longPreferencesKey("sd_color")
        val sides = stringPreferencesKey("sides")
        val global = stringPreferencesKey("global_view")
        val recent = booleanPreferencesKey("show_recent")
        val vault = booleanPreferencesKey("show_vault")
        val trash = booleanPreferencesKey("show_trash")
        val protection = stringPreferencesKey("protection")
        val verify = booleanPreferencesKey("verify_copies")
        val thumbs = intPreferencesKey("thumb_cache_mb")
        val grid = intPreferencesKey("grid_columns")
        val seeded = booleanPreferencesKey("pins_seeded")
    }

    val settings: Flow<ExploreSettings> = store.data.map { p ->
        ExploreSettings(
            internalColor = p[Keys.internal] ?: ExploreSettings.DEFAULT_INTERNAL,
            sdColor = p[Keys.sd] ?: ExploreSettings.DEFAULT_SD,
            sides = TreeSides.entries.firstOrNull { it.name == p[Keys.sides] } ?: TreeSides.BOTH,
            global = ViewOptions.decode(p[Keys.global]) ?: ViewOptions(),
            showRecent = p[Keys.recent] ?: true,
            showVault = p[Keys.vault] ?: true,
            showTrash = p[Keys.trash] ?: true,
            protection = ProtectionMode.entries.firstOrNull { it.name == p[Keys.protection] } ?: ProtectionMode.BLOCK,
            verifyCopies = p[Keys.verify] ?: true,
            thumbCacheMb = p[Keys.thumbs] ?: 200,
            gridColumns = p[Keys.grid] ?: 3,
            pinsSeeded = p[Keys.seeded] ?: false,
        )
    }

    suspend fun setColors(internal: Long?, sd: Long?) = store.edit {
        if (internal != null) it[Keys.internal] = internal
        if (sd != null) it[Keys.sd] = sd
    }

    suspend fun resetColors() = store.edit {
        it.remove(Keys.internal)
        it.remove(Keys.sd)
    }

    suspend fun setSides(s: TreeSides) = store.edit { it[Keys.sides] = s.name }
    suspend fun setGlobal(v: ViewOptions) = store.edit { it[Keys.global] = v.encode() }
    suspend fun setShowRecent(on: Boolean) = store.edit { it[Keys.recent] = on }
    suspend fun setShowVault(on: Boolean) = store.edit { it[Keys.vault] = on }
    suspend fun setShowTrash(on: Boolean) = store.edit { it[Keys.trash] = on }
    suspend fun setProtection(m: ProtectionMode) = store.edit { it[Keys.protection] = m.name }
    suspend fun setVerify(on: Boolean) = store.edit { it[Keys.verify] = on }
    suspend fun setThumbCacheMb(mb: Int) = store.edit { it[Keys.thumbs] = mb }
    suspend fun setGridColumns(n: Int) = store.edit { it[Keys.grid] = n }
    suspend fun setPinsSeeded() = store.edit { it[Keys.seeded] = true }
}
