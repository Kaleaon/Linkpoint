package app.linkpoint.wear.data

import app.linkpoint.core.wear.WearCameraStatusSnapshot
import app.linkpoint.core.wear.WearDataLayerPaths
import app.linkpoint.core.wear.WearImUnreadSnapshot
import app.linkpoint.core.wear.WearPresenceSnapshot
import app.linkpoint.core.wear.WearRadarSnapshot
import app.linkpoint.core.wear.WearRoutinesSnapshot
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.WearableListenerService

/**
 * Watch-side [WearableListenerService] receiving `/linkpoint/` DataItem updates from the phone
 * and refreshing [WearPresenceStore], Tiles, Complications, and interactive companion screens.
 */
class WearPresenceListenerService : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        super.onDataChanged(dataEvents)
        try {
            for (event in dataEvents) {
                val path = event.dataItem.uri.path ?: continue
                when (event.type) {
                    DataEvent.TYPE_CHANGED -> {
                        val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap
                        when (path) {
                            WearDataLayerPaths.PRESENCE_DATA_PATH -> {
                                WearPresenceStore.update(this, WearPresenceDataMapCodec.fromDataMap(dataMap))
                            }

                            WearDataLayerPaths.IM_UNREAD_DATA_PATH -> {
                                WearPresenceStore.updateUnreadIms(this, WearPresenceDataMapCodec.unreadImsFromDataMap(dataMap))
                            }

                            WearDataLayerPaths.RADAR_NEARBY_DATA_PATH -> {
                                WearPresenceStore.updateNearbyRadar(this, WearPresenceDataMapCodec.radarFromDataMap(dataMap))
                            }

                            WearDataLayerPaths.ROUTINES_STATE_DATA_PATH -> {
                                WearPresenceStore.updateRoutines(this, WearPresenceDataMapCodec.routinesFromDataMap(dataMap))
                            }

                            WearDataLayerPaths.CAMERA_STATUS_DATA_PATH -> {
                                WearPresenceStore.updateCameraStatus(this, WearPresenceDataMapCodec.cameraStatusFromDataMap(dataMap))
                            }
                        }
                    }

                    DataEvent.TYPE_DELETED -> {
                        when (path) {
                            WearDataLayerPaths.PRESENCE_DATA_PATH -> {
                                WearPresenceStore.update(this, WearPresenceSnapshot.OFFLINE)
                            }

                            WearDataLayerPaths.IM_UNREAD_DATA_PATH -> {
                                WearPresenceStore.updateUnreadIms(this, WearImUnreadSnapshot.EMPTY)
                            }

                            WearDataLayerPaths.RADAR_NEARBY_DATA_PATH -> {
                                WearPresenceStore.updateNearbyRadar(this, WearRadarSnapshot.EMPTY)
                            }

                            WearDataLayerPaths.ROUTINES_STATE_DATA_PATH -> {
                                WearPresenceStore.updateRoutines(this, WearRoutinesSnapshot.EMPTY)
                            }

                            WearDataLayerPaths.CAMERA_STATUS_DATA_PATH -> {
                                WearPresenceStore.updateCameraStatus(this, WearCameraStatusSnapshot.IDLE)
                            }
                        }
                    }
                }
            }
        } finally {
            dataEvents.release()
        }
    }
}
