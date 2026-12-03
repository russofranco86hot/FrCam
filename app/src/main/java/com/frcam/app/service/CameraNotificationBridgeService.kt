package com.frcam.app.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.frcam.app.backup.TelegramBackupEngine
import com.frcam.app.data.AppSettings
import com.frcam.app.data.CameraRepository
import com.frcam.app.data.MotionEventStore
import com.frcam.app.media.CameraMediaEngine
import com.frcam.app.model.CameraBrand
import com.frcam.app.model.CameraConfig
import com.frcam.app.protocol.RingCloudClient
import com.frcam.app.protocol.V380NativeProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Modo Puente Nativo (0% batería en segundo plano):
 * Escucha las notificaciones push nativas enviadas por las apps oficiales de las cámaras
 * (V380 Pro, Ring, EZVIZ, Tapo, etc. — disparadas por el propio sensor hardware de la cámara vía FCM)
 * y las reenvía instantáneamente a Telegram junto con una captura fresca o la imagen adjunta.
 *
 * No mantiene ningún bucle ni decodificador activo en segundo plano, evitando alertas de
 * consumo anómalo de batería en Samsung One UI.
 */
class CameraNotificationBridgeService : NotificationListenerService() {

    companion object {
        private const val TAG = "FrCamNotifBridge"
        private val lastForwardedMs = ConcurrentHashMap<String, Long>()

        /** Nombres exactos que puede devolver [detectSourceBrand], para el listado de interruptores en Ajustes. */
        val KNOWN_BRIDGE_SOURCES = listOf(
            "V380 Pro", "Ring", "EZVIZ", "Hikvision", "TP-Link Tapo", "V720", "Eye4",
            "Reolink", "Wyze", "eufy Security", "Amcrest", "Dahua/Imou", "Xiaomi Home"
        )

        fun isNotificationAccessGranted(context: Context): Boolean {
            return try {
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                val flat = ComponentName(context, CameraNotificationBridgeService::class.java).flattenToString()
                enabled.contains(flat, ignoreCase = true) ||
                    enabled.contains(context.packageName, ignoreCase = true)
            } catch (_: Exception) {
                false
            }
        }

        fun openNotificationAccessSettings(context: Context) {
            try {
                val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
            }
        }

        private fun detectSourceBrand(pkg: String): Pair<String, CameraBrand?>? {
            val p = pkg.lowercase(Locale.ROOT)
            return when {
                p.contains("v380") || p.contains("macrovideo") || p.contains("av380") -> "V380 Pro" to CameraBrand.V380_PRO
                p == "com.ringapp" || p.startsWith("com.ring.") -> "Ring" to CameraBrand.RING_CLOUD
                p.contains("ezviz") -> "EZVIZ" to CameraBrand.EZVIZ
                p.contains("hikvision") || p.contains("hikconnect") -> "Hikvision" to CameraBrand.HIKVISION
                p.contains("tplink") || p.contains("tapo") -> "TP-Link Tapo" to CameraBrand.TPLINK_TAPO
                p.contains("v720") || p.contains("naxclow") -> "V720" to CameraBrand.V720_NAXCLOW
                p.contains("eye4") || p.contains("vstarcam") -> "Eye4" to CameraBrand.EYE4_VSTARCAM
                p.contains("reolink") -> "Reolink" to CameraBrand.REOLINK
                // Wyze app (com.hualai) y eufy Security (com.oceanwing.battery.cam) no tienen el nombre
                // de la marca en el paquete: hay que matchear por el nombre real del desarrollador.
                p.contains("hualai") -> "Wyze" to CameraBrand.ONVIF_GENERIC
                p.contains("oceanwing") -> "eufy Security" to CameraBrand.ONVIF_GENERIC
                p.contains("amcrest") -> "Amcrest" to CameraBrand.DAHUA
                // Familia Dahua OEM (com.mm.android.*): DMSS, gDMSS, iDMSS, Imou Life, Lechange, etc.
                p.contains("mm.android") || p.contains("imou") || p.contains("dmss") -> "Dahua/Imou" to CameraBrand.DAHUA
                p.contains("xiaomi.smarthome") || p.contains("mi.global.home") -> "Xiaomi Home" to CameraBrand.ONVIF_GENERIC
                else -> null
            }
        }

        private fun isLikelyMotionOrAlarmAlert(pkg: String, title: String, text: String): Boolean {
            val combined = "$title $text".lowercase(Locale.ROOT)
            // Filtrar avisos de comunidad/promociones en Ring Neighbors
            if (pkg.contains("ring", ignoreCase = true)) {
                val ignoreWords = listOf("neighbor", "vecino", "offer", "oferta", "discount", "descuento", "plan", "protect", "battery", "batería")
                if (ignoreWords.any { it in combined } &&
                    listOf("motion", "movimiento", "doorbell", "timbre", "ring", "person", "persona", "front", "puerta").none { it in combined }
                ) {
                    return false
                }
            }
            val alertKeywords = listOf(
                "motion", "movimiento", "movi", "alarm", "alarma", "alert", "alerta",
                "person", "persona", "human", "humano", "detect", "detectad", "intrusion",
                "doorbell", "timbre", "ring", "visitor", "visita", "activity", "actividad",
                "pet", "mascota", "vehicle", "vehículo", "car", "auto", "sound", "sonido", "cry"
            )
            // En apps V380, casi cualquier notificación no persistente es una alarma de cámara
            if (pkg.contains("v380", ignoreCase = true) || pkg.contains("macrovideo", ignoreCase = true)) {
                val nonAlert = listOf("update", "actualiz", "cloud", "nube", "vip", "promo", "coupon", "cupón", "offline", "desconect")
                if (nonAlert.any { it in combined } && alertKeywords.none { it in combined }) {
                    return false
                }
                return true
            }
            return alertKeywords.any { it in combined }
        }
    }

    private val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        AppSettings.init(applicationContext)
    }

    override fun onDestroy() {
        bridgeScope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == applicationContext.packageName) return

        // Ignorar notificaciones persistentes / en curso
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        AppSettings.init(applicationContext)
        if (!AppSettings.nativePushBridgeEnabled) return

        val sourceInfo = detectSourceBrand(pkg) ?: return
        val (sourceAppName, brand) = sourceInfo
        if (!AppSettings.isBridgeSourceEnabled(sourceAppName)) return

        val extras = notif.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val shortText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val detailText = bigText.ifBlank { shortText }

        if (title.isBlank() && detailText.isBlank()) return
        if (!isLikelyMotionOrAlarmAlert(pkg, title, detailText)) return

        // Antiduplicado de 15 segundos por fuente+título
        val dedupeKey = "$pkg|$title"
        val now = System.currentTimeMillis()
        val prev = lastForwardedMs[dedupeKey] ?: 0L
        if (now - prev < 15_000L) return
        lastForwardedMs[dedupeKey] = now

        // Extraer imagen adjunta de la notificación si existe (0 ms y 0% batería extra)
        val embeddedBitmap = extractNotificationBitmap(notif)

        Log.i(TAG, "Alerta nativa interceptada de $sourceAppName: '$title' - '$detailText'")

        bridgeScope.launch {
            try {
                val repo = CameraRepository(applicationContext)
                val cameras = try { repo.camerasFlow.first() } catch (_: Exception) { emptyList() }
                val ringToken = try { repo.ringRefreshTokenFlow.first() } catch (_: Exception) { "" }
                if (ringToken.isNotBlank()) {
                    RingCloudClient.setSavedRefreshToken(ringToken)
                }

                val matchedCamera = matchCamera(cameras, brand, title, detailText)
                val displayCamName = matchedCamera?.name?.ifBlank { null }
                    ?: title.ifBlank { sourceAppName }

                // Intentar capturar un fotograma fresco de la cámara si la tenemos configurada;
                // si no, usar la miniatura/foto embebida en la propia notificación.
                var freshBitmap: Bitmap? = null
                if (matchedCamera != null) {
                    freshBitmap = tryFetchFreshSnapshot(matchedCamera)
                }

                val bestBitmap = freshBitmap ?: embeddedBitmap
                val jpegBytes: ByteArray? = bestBitmap?.let { bmp ->
                    try {
                        if (!bmp.isRecycled) {
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
                            baos.toByteArray()
                        } else null
                    } catch (_: Exception) {
                        null
                    }
                }

                val timeStr = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date(now))
                val aiNote = buildString {
                    append("📡 Sensor nativo ($sourceAppName)")
                    if (detailText.isNotBlank()) {
                        append(" • ")
                        append(detailText.take(120))
                    }
                }

                // Respeta el interruptor maestro de Telegram y, si la cámara fue identificada,
                // también su interruptor propio de Telegram (independiente del aviso push).
                val telegramReady = AppSettings.telegramEnabled &&
                    AppSettings.telegramBotToken.isNotBlank() &&
                    AppSettings.telegramChatId.isNotBlank()
                val wantsTelegram = telegramReady && (matchedCamera?.notifyTelegramOnMotion ?: true)

                if (wantsTelegram) {
                    val res = if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                        TelegramBackupEngine.sendMotionAlert(
                            botToken = AppSettings.telegramBotToken,
                            chatId = AppSettings.telegramChatId,
                            cameraName = displayCamName,
                            gifFile = null,
                            snapshot = null,
                            aiLabel = aiNote,
                            timestampStr = timeStr,
                            motionPercent = 0f,
                            snapshotJpegBytes = jpegBytes
                        )
                    } else {
                        TelegramBackupEngine.sendTextAlert(
                            botToken = AppSettings.telegramBotToken,
                            chatId = AppSettings.telegramChatId,
                            cameraName = displayCamName,
                            sourceLabel = sourceAppName,
                            detailText = detailText.ifBlank { title },
                            timestampStr = timeStr
                        )
                    }
                    res.fold(
                        onSuccess = { Log.i(TAG, "✅ Alerta nativa de $displayCamName reenviada a Telegram") },
                        onFailure = { Log.w(TAG, "❌ Error reenviando alerta nativa a Telegram: ${it.message}") }
                    )
                }

                // Si identificamos la cámara y tiene el aviso push activado, además mostrar la
                // notificación propia de FrCam (celular + reloj) con la misma foto que ya tenemos
                // en memoria — sin decodificar video ni mantener ningún bucle activo — y sumarla
                // al historial de movimiento de la app, igual que una detección propia de FrCam.
                if (matchedCamera != null && matchedCamera.notifyPushOnMotion && bestBitmap != null && !bestBitmap.isRecycled) {
                    try {
                        val pushBitmap = bestBitmap.copy(Bitmap.Config.ARGB_8888, false)
                        // notifyMotionDetected ya persiste el evento en la Galería (con source="bridge").
                        CameraMediaEngine.notifyMotionDetected(
                            context = applicationContext,
                            cameraId = matchedCamera.id,
                            cameraName = displayCamName,
                            motionPercent = 0f,
                            rawBitmap = pushBitmap,
                            burstFrames = listOf(pushBitmap),
                            aiDetection = null,
                            notifyPush = true,
                            // Telegram ya se mandó (o se descartó) arriba con el formato propio del puente;
                            // no duplicar el envío desde notifyMotionDetected.
                            notifyTelegram = false,
                            eventSource = "bridge"
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "No se pudo mostrar la notificación push desde el puente: ${e.message}")
                    }
                } else {
                    // El push está apagado, o no pudimos identificar la cámara, o la notificación de la
                    // app oficial era solo texto (sin foto). Igual dejamos constancia en la Galería con
                    // la etiqueta "Puente": si hay foto la usamos; si no, generamos una placa con el texto.
                    try {
                        val hasImage = bestBitmap != null && !bestBitmap.isRecycled
                        val galleryBitmap = if (hasImage) bestBitmap!! else makeBridgePlaceholder(displayCamName, sourceAppName, detailText.ifBlank { title }, timeStr)
                        MotionEventStore.record(
                            context = applicationContext,
                            cameraId = matchedCamera?.id ?: "bridge_${brand?.name ?: "cam"}",
                            cameraName = displayCamName,
                            timestampMs = now,
                            snapshotJpeg = if (hasImage) jpegBytes else null,
                            snapshotBitmap = galleryBitmap,
                            aiCategory = "GENERAL",
                            aiLabel = "📡 ${sourceAppName}",
                            motionScorePercent = 0f,
                            gifPath = null,
                            source = "bridge"
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "No se pudo guardar el evento del puente en la Galería: ${e.message}")
                    }
                }

                if (freshBitmap != null && !freshBitmap.isRecycled) {
                    runCatching { freshBitmap.recycle() }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error procesando alerta nativa de $sourceAppName", e)
            }
        }
    }

    /** Placa simple para eventos del puente que llegan solo como texto (sin foto adjunta). */
    private fun makeBridgePlaceholder(cameraName: String, sourceApp: String, detail: String, timeStr: String): Bitmap {
        val w = 480
        val h = 270
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.parseColor("#0F172A"))
        val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#34D399"); textSize = 22f }
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 30f; isFakeBoldText = true }
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#94A3B8"); textSize = 20f }
        canvas.drawText("Puente - $sourceApp", 24f, 54f, accent)
        canvas.drawText(cameraName.take(26), 24f, 118f, title)
        canvas.drawText(timeStr, 24f, 156f, sub)
        canvas.drawText(detail.replace("\n", " ").take(44), 24f, 196f, sub)
        canvas.drawText("Alerta de la app oficial (sin foto adjunta)", 24f, 232f, sub)
        return bmp
    }

    private fun matchCamera(
        cameras: List<CameraConfig>,
        brand: CameraBrand?,
        title: String,
        text: String
    ): CameraConfig? {
        if (cameras.isEmpty()) return null
        val haystack = "$title $text".lowercase(Locale.ROOT)

        // 1. Coincidencia exacta por nombre o Device ID de la cámara
        cameras.firstOrNull { cam ->
            (cam.name.length >= 3 && haystack.contains(cam.name.lowercase(Locale.ROOT))) ||
                (cam.deviceId.length >= 5 && haystack.contains(cam.deviceId.lowercase(Locale.ROOT)))
        }?.let { return it }

        // 2. Coincidencia por marca, priorizando cámaras con vigilancia activada
        if (brand != null) {
            cameras.firstOrNull { it.brand == brand && it.motionDetectionEnabled }?.let { return it }
            cameras.firstOrNull { it.brand == brand }?.let { return it }
        }
        return null
    }

    private suspend fun tryFetchFreshSnapshot(camera: CameraConfig): Bitmap? {
        return try {
            when {
                camera.isRingCloudNative() -> {
                    val doorbotId = camera.deviceId.trim().filter(Char::isDigit).toLongOrNull() ?: 0L
                    if (doorbotId > 0L) {
                        RingCloudClient.triggerSnapshotUpdate(doorbotId)
                        RingCloudClient.fetchDeviceSnapshot(doorbotId)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                    } else null
                }
                camera.isV380NativeProtocol() -> {
                    V380NativeProtocol.fetchNativeSampleFrame(camera)
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractNotificationBitmap(notif: Notification): Bitmap? {
        try {
            val extras = notif.extras
            val pic = extras?.getParcelable<Bitmap>(Notification.EXTRA_PICTURE)
            if (pic != null && !pic.isRecycled && pic.width >= 64 && pic.height >= 64) {
                return pic
            }
            val icon = notif.getLargeIcon()
            if (icon != null) {
                val drawable = icon.loadDrawable(applicationContext)
                if (drawable is BitmapDrawable && drawable.bitmap != null && !drawable.bitmap.isRecycled) {
                    val b = drawable.bitmap
                    if (b.width >= 64 && b.height >= 64) return b
                } else if (drawable != null && drawable.intrinsicWidth >= 64 && drawable.intrinsicHeight >= 64) {
                    val bmp = Bitmap.createBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    drawable.setBounds(0, 0, canvas.width, canvas.height)
                    drawable.draw(canvas)
                    return bmp
                }
            }
        } catch (_: Exception) {
        }
        return null
    }
}
