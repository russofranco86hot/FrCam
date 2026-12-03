package com.frcam.wear

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Construye y muestra en el propio reloj (Wear OS) la notificación de movimiento que llega
 * desde el celular, con la foto del momento cuando está disponible (no solo texto).
 *
 * Se publica primero sin foto (apenas llega el aviso por MessageClient, para que el reloj
 * vibre al instante) y luego se actualiza con la imagen real (recibida por Data Layer Asset,
 * que tarda un poco más en llegar) usando el mismo ID de notificación por cámara.
 */
object WearMotionNotifier {

    private const val CHANNEL_ID = "frcam_wear_motion"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Movimiento de cámaras",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Avisos de movimiento detectado por FrCam, con foto del momento"
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
    }

    /** ID de notificación estable por cámara: permite actualizar el mismo aviso cuando llega la foto. */
    fun notificationIdFor(cameraId: String): Int = ("motion_" + cameraId).hashCode()

    fun showMotionNotification(
        context: Context,
        cameraId: String,
        cameraName: String,
        timeStr: String,
        aiLabel: String?,
        score: Int,
        snapshot: Bitmap? = null
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        ensureChannel(context)

        val title = if (!aiLabel.isNullOrBlank()) {
            "🚨 $aiLabel — $cameraName"
        } else {
            "🚨 Movimiento — $cameraName"
        }
        val text = "$timeStr • $score% actividad"

        val openIntent = android.content.Intent(context, WearMainActivity::class.java).apply {
            flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = android.app.PendingIntent.getActivity(
            context,
            cameraId.hashCode(),
            openIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            // CATEGORY_EVENT, no CATEGORY_ALARM: evita que esta alerta se salte "No Molestar" del reloj
            // (Android deja pasar las alarmas por defecto, que no es lo que corresponde para un aviso de cámara).
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            // Marca como notificación "local" propia del reloj (no un espejo del celular),
            // así no desaparece cuando se descarta la del teléfono.
            .setLocalOnly(true)

        if (snapshot != null && !snapshot.isRecycled) {
            builder.setLargeIcon(snapshot)
            builder.setStyle(
                NotificationCompat.BigPictureStyle()
                    .bigPicture(snapshot)
                    .bigLargeIcon(null as Bitmap?)
                    .setSummaryText(text)
            )
            // En Wear OS la foto se ve a pantalla completa detrás de la notificación con
            // WearableExtender.setBackground (BigPictureStyle es patrón de teléfono y no se
            // renderiza igual en el reloj).
            builder.extend(
                NotificationCompat.WearableExtender().setBackground(snapshot)
            )
        }

        try {
            NotificationManagerCompat.from(context).notify(notificationIdFor(cameraId), builder.build())
        } catch (_: SecurityException) {
            // Permiso revocado entre el check y el notify; se ignora silenciosamente.
        }
    }
}
