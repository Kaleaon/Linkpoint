package app.linkpoint.wear.data

import android.content.ComponentName
import android.content.Context
import androidx.core.content.edit
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.wear.WearCameraStatusSnapshot
import app.linkpoint.core.wear.WearCompanionKeys
import app.linkpoint.core.wear.WearDataLayerPaths
import app.linkpoint.core.wear.WearImUnreadSnapshot
import app.linkpoint.core.wear.WearPresenceKeys
import app.linkpoint.core.wear.WearPresenceSnapshot
import app.linkpoint.core.wear.WearRadarSnapshot
import app.linkpoint.core.wear.WearRoutinesSnapshot
import app.linkpoint.wear.complication.LinkpointComplicationService
import app.linkpoint.wear.locale.WearLocaleHelper
import app.linkpoint.wear.tile.LinkpointTileService
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure DataMap <-> Wear snapshot codecs for the `:wear` companion module.
 */
object WearPresenceDataMapCodec {
    fun fromDataMap(dataMap: DataMap): WearPresenceSnapshot {
        val connected = dataMap.getBoolean(WearPresenceKeys.CONNECTED, false)
        val updatedAtMs = dataMap.getLong(WearPresenceKeys.UPDATED_AT_MS, 0L)
        val appLanguageTag = dataMap.getString(WearPresenceKeys.KEY_APP_LANGUAGE_TAG).orEmpty().trim()
        if (!connected) {
            return WearPresenceSnapshot.OFFLINE.copy(
                updatedAtMs = updatedAtMs.coerceAtLeast(0L),
                appLanguageTag = appLanguageTag,
            )
        }
        return WearPresenceSnapshot(
            connected = true,
            regionName = dataMap.getString(WearPresenceKeys.REGION_NAME),
            onlineFriendsCount = dataMap.getInt(WearPresenceKeys.ONLINE_FRIENDS_COUNT, 0),
            unreadImCount = dataMap.getInt(WearPresenceKeys.UNREAD_IM_COUNT, 0),
            voiceActive = dataMap.getBoolean(WearPresenceKeys.VOICE_ACTIVE, false),
            voiceMuted = dataMap.getBoolean(WearPresenceKeys.VOICE_MUTED, false),
            presenceStatus = PresenceStatus.fromKey(dataMap.getString(WearPresenceKeys.PRESENCE_STATUS)),
            updatedAtMs = updatedAtMs,
            appLanguageTag = appLanguageTag,
        ).normalized()
    }

    fun toDataMap(snapshot: WearPresenceSnapshot): DataMap {
        val norm = snapshot.normalized()
        return DataMap().apply {
            putBoolean(WearPresenceKeys.CONNECTED, norm.connected)
            norm.regionName?.let { region ->
                putString(WearPresenceKeys.REGION_NAME, region)
            }
            putInt(WearPresenceKeys.ONLINE_FRIENDS_COUNT, norm.onlineFriendsCount)
            putInt(WearPresenceKeys.UNREAD_IM_COUNT, norm.unreadImCount)
            putBoolean(WearPresenceKeys.VOICE_ACTIVE, norm.voiceActive)
            putBoolean(WearPresenceKeys.VOICE_MUTED, norm.voiceMuted)
            putString(WearPresenceKeys.PRESENCE_STATUS, norm.presenceStatus.name)
            putLong(WearPresenceKeys.UPDATED_AT_MS, norm.updatedAtMs)
            putString(WearPresenceKeys.KEY_APP_LANGUAGE_TAG, norm.appLanguageTag)
        }
    }

    fun unreadImsFromDataMap(dataMap: DataMap): WearImUnreadSnapshot = WearImUnreadSnapshot.fromJsonString(dataMap.getString(WearCompanionKeys.PAYLOAD_JSON))

    fun toDataMap(snapshot: WearImUnreadSnapshot): DataMap {
        val norm = snapshot.normalized()
        return DataMap().apply {
            putString(WearCompanionKeys.PAYLOAD_JSON, norm.toJsonString())
            putLong(WearCompanionKeys.UPDATED_AT_MS, norm.updatedAtMs)
        }
    }

    fun radarFromDataMap(dataMap: DataMap): WearRadarSnapshot = WearRadarSnapshot.fromJsonString(dataMap.getString(WearCompanionKeys.PAYLOAD_JSON))

    fun toDataMap(snapshot: WearRadarSnapshot): DataMap {
        val norm = snapshot.normalized()
        return DataMap().apply {
            putString(WearCompanionKeys.PAYLOAD_JSON, norm.toJsonString())
            putLong(WearCompanionKeys.UPDATED_AT_MS, norm.updatedAtMs)
        }
    }

    fun routinesFromDataMap(dataMap: DataMap): WearRoutinesSnapshot = WearRoutinesSnapshot.fromJsonString(dataMap.getString(WearCompanionKeys.PAYLOAD_JSON))

    fun toDataMap(snapshot: WearRoutinesSnapshot): DataMap {
        val norm = snapshot.normalized()
        return DataMap().apply {
            putString(WearCompanionKeys.PAYLOAD_JSON, norm.toJsonString())
            putLong(WearCompanionKeys.UPDATED_AT_MS, norm.updatedAtMs)
        }
    }

    fun cameraStatusFromDataMap(dataMap: DataMap): WearCameraStatusSnapshot = WearCameraStatusSnapshot.fromJsonString(dataMap.getString(WearCompanionKeys.PAYLOAD_JSON))

    fun toDataMap(snapshot: WearCameraStatusSnapshot): DataMap {
        val norm = snapshot.normalized()
        return DataMap().apply {
            putString(WearCompanionKeys.PAYLOAD_JSON, norm.toJsonString())
            putLong(WearCompanionKeys.UPDATED_AT_MS, norm.updatedAtMs)
        }
    }
}

/**
 * Watch-local cache of the latest presence and interactive companion snapshots received from the
 * phone over the Wearable Data Layer. Persists to [android.content.SharedPreferences] so Tiles,
 * Complications, and Wear Compose immediately render the latest known state across process restarts.
 */
object WearPresenceStore {
    private const val PREFS_NAME = "linkpoint_wear_presence"
    private const val KEY_IM_UNREAD_JSON = "im_unread_json"
    private const val KEY_RADAR_JSON = "radar_nearby_json"
    private const val KEY_ROUTINES_JSON = "routines_state_json"
    private const val KEY_CAMERA_STATUS_JSON = "camera_status_json"

    private val lock = Any()
    private val _snapshot = MutableStateFlow(WearPresenceSnapshot.OFFLINE)
    private val _unreadIms = MutableStateFlow(WearImUnreadSnapshot.EMPTY)
    private val _nearbyRadar = MutableStateFlow(WearRadarSnapshot.EMPTY)
    private val _routines = MutableStateFlow(WearRoutinesSnapshot.EMPTY)
    private val _cameraStatus = MutableStateFlow(WearCameraStatusSnapshot.IDLE)

    @Volatile
    private var hydrated = false

    internal var tileUpdateDispatcher: (Context) -> Unit = { context ->
        val appContext = context.applicationContext ?: context
        val _ = runCatching {
            TileService.getUpdater(appContext).requestUpdate(LinkpointTileService::class.java)
        }
    }

    internal var complicationUpdateDispatcher: (Context) -> Unit = { context ->
        val appContext = context.applicationContext ?: context
        val _ = runCatching {
            ComplicationDataSourceUpdateRequester
                .create(
                    appContext,
                    ComponentName(appContext, LinkpointComplicationService::class.java),
                ).requestUpdateAll()
        }
    }

    internal var localeApplier: (Context, String) -> Unit = { context, languageTag ->
        WearLocaleHelper.applySyncedLocale(context, languageTag)
    }

    val snapshot: StateFlow<WearPresenceSnapshot> = _snapshot.asStateFlow()
    val unreadIms: StateFlow<WearImUnreadSnapshot> = _unreadIms.asStateFlow()
    val nearbyRadar: StateFlow<WearRadarSnapshot> = _nearbyRadar.asStateFlow()
    val routines: StateFlow<WearRoutinesSnapshot> = _routines.asStateFlow()
    val cameraStatus: StateFlow<WearCameraStatusSnapshot> = _cameraStatus.asStateFlow()

    fun read(context: Context): WearPresenceSnapshot {
        ensureHydrated(context)
        return _snapshot.value
    }

    fun readUnreadIms(context: Context): WearImUnreadSnapshot {
        ensureHydrated(context)
        return _unreadIms.value
    }

    fun readNearbyRadar(context: Context): WearRadarSnapshot {
        ensureHydrated(context)
        return _nearbyRadar.value
    }

    fun readRoutines(context: Context): WearRoutinesSnapshot {
        ensureHydrated(context)
        return _routines.value
    }

    fun readCameraStatus(context: Context): WearCameraStatusSnapshot {
        ensureHydrated(context)
        return _cameraStatus.value
    }

    fun update(context: Context, candidate: WearPresenceSnapshot) {
        val normalized = candidate.normalized()
        val loadedBeforeUpdate = if (!hydrated) loadAllFromPreferences(context) else null
        val changed = synchronized(lock) {
            val prev = if (!hydrated) {
                applyLoadedLocked(loadedBeforeUpdate ?: loadAllFromPreferences(context))
                _snapshot.value
            } else {
                _snapshot.value
            }
            _snapshot.value = normalized
            prev != normalized
        }
        saveToPreferences(context, normalized)
        val _ = runCatching { localeApplier(context, normalized.appLanguageTag) }
        if (changed) {
            val _ = runCatching { tileUpdateDispatcher(context) }
            val _ = runCatching { complicationUpdateDispatcher(context) }
        }
    }

    fun updateUnreadIms(context: Context, candidate: WearImUnreadSnapshot) {
        val normalized = candidate.normalized()
        ensureHydrated(context)
        synchronized(lock) {
            _unreadIms.value = normalized
        }
        saveJsonPreference(context, KEY_IM_UNREAD_JSON, normalized.toJsonString())
    }

    fun updateNearbyRadar(context: Context, candidate: WearRadarSnapshot) {
        val normalized = candidate.normalized()
        ensureHydrated(context)
        synchronized(lock) {
            _nearbyRadar.value = normalized
        }
        saveJsonPreference(context, KEY_RADAR_JSON, normalized.toJsonString())
    }

    fun updateRoutines(context: Context, candidate: WearRoutinesSnapshot) {
        val normalized = candidate.normalized()
        ensureHydrated(context)
        synchronized(lock) {
            _routines.value = normalized
        }
        saveJsonPreference(context, KEY_ROUTINES_JSON, normalized.toJsonString())
    }

    fun updateCameraStatus(context: Context, candidate: WearCameraStatusSnapshot) {
        val normalized = candidate.normalized()
        ensureHydrated(context)
        synchronized(lock) {
            _cameraStatus.value = normalized
        }
        saveJsonPreference(context, KEY_CAMERA_STATUS_JSON, normalized.toJsonString())
    }

    /**
     * Pulls all cached `/linkpoint/` DataItems from the local Wearable DataClient so
     * cold-launched watch UI immediately reflects the phone's last published state.
     */
    fun hydrateFromDataClient(context: Context) {
        val appContext = context.applicationContext ?: context
        val _ = runCatching {
            val _ = Wearable.getDataClient(appContext)
                .dataItems
                .addOnSuccessListener { buffer ->
                    try {
                        for (item in buffer) {
                            val dataMap = DataMapItem.fromDataItem(item).dataMap
                            when (item.uri.path) {
                                WearDataLayerPaths.PRESENCE_DATA_PATH -> {
                                    update(appContext, WearPresenceDataMapCodec.fromDataMap(dataMap))
                                }

                                WearDataLayerPaths.IM_UNREAD_DATA_PATH -> {
                                    updateUnreadIms(appContext, WearPresenceDataMapCodec.unreadImsFromDataMap(dataMap))
                                }

                                WearDataLayerPaths.RADAR_NEARBY_DATA_PATH -> {
                                    updateNearbyRadar(appContext, WearPresenceDataMapCodec.radarFromDataMap(dataMap))
                                }

                                WearDataLayerPaths.ROUTINES_STATE_DATA_PATH -> {
                                    updateRoutines(appContext, WearPresenceDataMapCodec.routinesFromDataMap(dataMap))
                                }

                                WearDataLayerPaths.CAMERA_STATUS_DATA_PATH -> {
                                    updateCameraStatus(appContext, WearPresenceDataMapCodec.cameraStatusFromDataMap(dataMap))
                                }
                            }
                        }
                    } finally {
                        buffer.release()
                    }
                }
        }
    }

    internal fun resetForTesting() {
        synchronized(lock) {
            hydrated = false
            _snapshot.value = WearPresenceSnapshot.OFFLINE
            _unreadIms.value = WearImUnreadSnapshot.EMPTY
            _nearbyRadar.value = WearRadarSnapshot.EMPTY
            _routines.value = WearRoutinesSnapshot.EMPTY
            _cameraStatus.value = WearCameraStatusSnapshot.IDLE
        }
        tileUpdateDispatcher = { context ->
            val appContext = context.applicationContext ?: context
            val _ = runCatching {
                TileService.getUpdater(appContext).requestUpdate(LinkpointTileService::class.java)
            }
        }
        complicationUpdateDispatcher = { context ->
            val appContext = context.applicationContext ?: context
            val _ = runCatching {
                ComplicationDataSourceUpdateRequester
                    .create(
                        appContext,
                        ComponentName(appContext, LinkpointComplicationService::class.java),
                    ).requestUpdateAll()
            }
        }
        localeApplier = { context, languageTag ->
            WearLocaleHelper.applySyncedLocale(context, languageTag)
        }
    }

    private data class PersistedState(
        val presence: WearPresenceSnapshot,
        val unreadIms: WearImUnreadSnapshot,
        val radar: WearRadarSnapshot,
        val routines: WearRoutinesSnapshot,
        val cameraStatus: WearCameraStatusSnapshot,
    )

    private fun ensureHydrated(context: Context) {
        if (hydrated) return
        val loaded = loadAllFromPreferences(context)
        synchronized(lock) {
            if (!hydrated) {
                applyLoadedLocked(loaded)
            }
        }
    }

    private fun applyLoadedLocked(loaded: PersistedState) {
        _snapshot.value = loaded.presence
        _unreadIms.value = loaded.unreadIms
        _nearbyRadar.value = loaded.radar
        _routines.value = loaded.routines
        _cameraStatus.value = loaded.cameraStatus
        hydrated = true
    }

    private fun loadAllFromPreferences(context: Context): PersistedState {
        val prefs = runCatching {
            (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return PersistedState(
            presence = WearPresenceSnapshot.OFFLINE,
            unreadIms = WearImUnreadSnapshot.EMPTY,
            radar = WearRadarSnapshot.EMPTY,
            routines = WearRoutinesSnapshot.EMPTY,
            cameraStatus = WearCameraStatusSnapshot.IDLE,
        )

        val connected = prefs.getBoolean(WearPresenceKeys.CONNECTED, false)
        val updatedAtMs = prefs.getLong(WearPresenceKeys.UPDATED_AT_MS, 0L)
        val appLanguageTag = prefs.getString(WearPresenceKeys.KEY_APP_LANGUAGE_TAG, "").orEmpty().trim()
        val presence = if (!connected) {
            WearPresenceSnapshot.OFFLINE.copy(
                updatedAtMs = updatedAtMs.coerceAtLeast(0L),
                appLanguageTag = appLanguageTag,
            )
        } else {
            WearPresenceSnapshot(
                connected = true,
                regionName = prefs.getString(WearPresenceKeys.REGION_NAME, null),
                onlineFriendsCount = prefs.getInt(WearPresenceKeys.ONLINE_FRIENDS_COUNT, 0),
                unreadImCount = prefs.getInt(WearPresenceKeys.UNREAD_IM_COUNT, 0),
                voiceActive = prefs.getBoolean(WearPresenceKeys.VOICE_ACTIVE, false),
                voiceMuted = prefs.getBoolean(WearPresenceKeys.VOICE_MUTED, false),
                presenceStatus = PresenceStatus.fromKey(prefs.getString(WearPresenceKeys.PRESENCE_STATUS, null)),
                updatedAtMs = updatedAtMs,
                appLanguageTag = appLanguageTag,
            ).normalized()
        }

        return PersistedState(
            presence = presence,
            unreadIms = WearImUnreadSnapshot.fromJsonString(prefs.getString(KEY_IM_UNREAD_JSON, null)),
            radar = WearRadarSnapshot.fromJsonString(prefs.getString(KEY_RADAR_JSON, null)),
            routines = WearRoutinesSnapshot.fromJsonString(prefs.getString(KEY_ROUTINES_JSON, null)),
            cameraStatus = WearCameraStatusSnapshot.fromJsonString(prefs.getString(KEY_CAMERA_STATUS_JSON, null)),
        )
    }

    private fun saveToPreferences(context: Context, snapshot: WearPresenceSnapshot) {
        val prefs = runCatching {
            (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return

        val _ = runCatching {
            prefs.edit {
                putBoolean(WearPresenceKeys.CONNECTED, snapshot.connected)
                putString(WearPresenceKeys.REGION_NAME, snapshot.regionName)
                putInt(WearPresenceKeys.ONLINE_FRIENDS_COUNT, snapshot.onlineFriendsCount)
                putInt(WearPresenceKeys.UNREAD_IM_COUNT, snapshot.unreadImCount)
                putBoolean(WearPresenceKeys.VOICE_ACTIVE, snapshot.voiceActive)
                putBoolean(WearPresenceKeys.VOICE_MUTED, snapshot.voiceMuted)
                putString(WearPresenceKeys.PRESENCE_STATUS, snapshot.presenceStatus.name)
                putLong(WearPresenceKeys.UPDATED_AT_MS, snapshot.updatedAtMs)
                putString(WearPresenceKeys.KEY_APP_LANGUAGE_TAG, snapshot.appLanguageTag)
            }
        }
    }

    private fun saveJsonPreference(context: Context, key: String, value: String) {
        val prefs = runCatching {
            (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return

        val _ = runCatching {
            prefs.edit {
                putString(key, value)
            }
        }
    }
}
