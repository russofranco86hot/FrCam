package com.frcam.wear

import android.util.Log
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

/**
 * Servicio en segundo plano que escucha los eventos de sincronización del celular en Wear OS.
 */
class WearCameraSyncService : WearableListenerService() {

    companion object {
        private const val TAG = "WearSyncService"
        private const val CAMERAS_PATH = "/frcam/cameras"
        private const val MOTION_ALERT_PATH = "/frcam/motion_alert"
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO)

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        for (event in dataEvents) {
            if (event.type != DataEvent.TYPE_CHANGED) continue
            val path = event.dataItem.uri.path
            when (path) {
                CAMERAS_PATH -> {
                    try {
                        val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap
                        val json = dataMap.getString("cameras_json")
                        if (!json.isNullOrBlank()) {
                            Log.d(TAG, "Cámaras recibidas via DataEvent en reloj")
                            WearCameraStorage.saveJsonString(applicationContext, json)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error procesando DataEvent de cámaras", e)
                    }
                }
                MOTION_ALERT_PATH -> {
                    try {
                        val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap
                        val cameraId = dataMap.getString("camera_id").orEmpty()
                        val cameraName = dataMap.getString("camera_name").orEmpty().ifBlank { "Cámara" }
                        val timeStr = dataMap.getString("time").orEmpty()
                        val aiLabel = dataMap.getString("ai_label")
                        val score = dataMap.getInt("score", 0)
                        val asset: Asset? = dataMap.getAsset("snapshot")
                        if (asset != null) {
                            // Descargar el Asset (foto JPEG) de forma asíncrona y recién ahí mostrar/actualizar
                            // la notificación, para no bloquear el listener de Wearable.
                            serviceScope.launch {
                                val bitmap = try {
                                    val fd = Wearable.getDataClient(applicationContext).getFdForAsset(asset).await()
                                    fd.inputStream.use { stream -> android.graphics.BitmapFactory.decodeStream(stream) }
                                } catch (e: Exception) {
                                    Log.w(TAG, "No se pudo decodificar la foto de movimiento: ${e.message}")
                                    null
                                }
                                WearMotionNotifier.showMotionNotification(
                                    context = applicationContext,
                                    cameraId = cameraId.ifBlank { cameraName },
                                    cameraName = cameraName,
                                    timeStr = timeStr,
                                    aiLabel = aiLabel,
                                    score = score,
                                    snapshot = bitmap
                                )
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error procesando DataEvent de alerta de movimiento", e)
                    }
                }
            }
        }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        when (messageEvent.path) {
            CAMERAS_PATH -> {
                try {
                    val json = String(messageEvent.data, Charsets.UTF_8)
                    if (json.isNotBlank()) {
                        Log.d(TAG, "Cámaras recibidas via MessageEvent en reloj")
                        WearCameraStorage.saveJsonString(applicationContext, json)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error procesando MessageEvent de cámaras", e)
                }
            }
            MOTION_ALERT_PATH -> {
                // Aviso de texto inmediato: hace vibrar y mostrar la notificación sin esperar la foto,
                // que llega poco después vía Data Layer Asset y actualiza esta misma notificación.
                try {
                    val text = String(messageEvent.data, Charsets.UTF_8)
                    val obj = JSONObject(text)
                    val cameraId = obj.optString("camera_id").ifBlank { obj.optString("camera_name") }
                    val cameraName = obj.optString("camera_name").ifBlank { "Cámara" }
                    val timeStr = obj.optString("time")
                    val aiLabel = obj.optString("ai_label").ifBlank { null }
                    val score = obj.optInt("score", 0)
                    WearMotionNotifier.showMotionNotification(
                        context = applicationContext,
                        cameraId = cameraId,
                        cameraName = cameraName,
                        timeStr = timeStr,
                        aiLabel = aiLabel,
                        score = score,
                        snapshot = null
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Error procesando MessageEvent de alerta de movimiento", e)
                }
            }
        }
    }
}
