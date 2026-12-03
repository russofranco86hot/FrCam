package com.frcam.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Calendar

/**
 * Niveles de sensibilidad del detector de movimiento.
 * Permite filtrar el viento, lluvia ligera y hojas de árboles en movimiento.
 */
enum class MotionSensitivity(
    val id: String,
    val title: String,
    val description: String,
    val minAreaPercent: Float,
    val pixelDelta: Int,
    val clusterRatioMin: Float
) {
    LOW(
        id = "low",
        title = "Baja (Anti-hojas y viento)",
        description = "Filtra hojas, ramas, lluvia y sombras. Requiere que un objeto denso (persona, vehículo o perro) ocupe al menos un 6% del encuadre.",
        minAreaPercent = 6.0f,
        pixelDelta = 28,
        clusterRatioMin = 0.20f
    ),
    MEDIUM(
        id = "medium",
        title = "Media (Equilibrada)",
        description = "Recomendada para patios y entradas. Filtra oscilaciones leves pero alerta eficazmente ante personas y vehículos.",
        minAreaPercent = 2.8f,
        pixelDelta = 20,
        clusterRatioMin = 0.14f
    ),
    HIGH(
        id = "high",
        title = "Alta (Sensible)",
        description = "Máxima sensibilidad ante cualquier cambio leve. Recomendada para interiores cerrados.",
        minAreaPercent = 1.2f,
        pixelDelta = 15,
        clusterRatioMin = 0.08f
    );

    companion object {
        fun fromId(id: String?): MotionSensitivity =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: MEDIUM
    }
}

/** Modos de grabación automática por cámara (se guardan en [com.frcam.app.model.CameraConfig.autoRecordMode]). */
object AutoRecordMode {
    const val OFF = "OFF"
    const val MOTION = "MOTION"
    const val SCHEDULE = "SCHEDULE"

    fun label(mode: String): String = when (mode) {
        MOTION -> "Al detectar movimiento"
        SCHEDULE -> "Franja horaria"
        else -> "Desactivada"
    }
}

/**
 * Ajustes generales de la aplicación (apariencia, grabación, sensibilidad y detección IA).
 * Los valores son estados de Compose: la UI se recompone sola al cambiarlos.
 */
object AppSettings {

    const val CREATOR = "russofranco86"

    private const val PREFS = "frcam_app_settings"
    private lateinit var prefs: SharedPreferences

    var amoled by mutableStateOf(true)
        private set
    var motionClipSeconds by mutableIntStateOf(20)
        private set
    var scheduleStartMinutes by mutableIntStateOf(22 * 60)
        private set
    var scheduleEndMinutes by mutableIntStateOf(6 * 60)
        private set
    var scheduleSegmentMinutes by mutableIntStateOf(5)
        private set
    var motionSensitivity by mutableStateOf(MotionSensitivity.MEDIUM)
        private set
    var aiDetectionEnabled by mutableStateOf(true)
        private set
    var aiFilterOnlySmart by mutableStateOf(false)
        private set

    // Respaldo Automático a Telegram
    var telegramEnabled by mutableStateOf(false)
        private set
    var telegramBotToken by mutableStateOf("")
        private set
    var telegramChatId by mutableStateOf("")
        private set

    // Vigilancia en Segundo Plano (con la app cerrada)
    var backgroundSurveillanceEnabled by mutableStateOf(false)
        private set
    var nativePushBridgeEnabled by mutableStateOf(false)
        private set
    /** Nombres de apps oficiales (ej. "V380 Pro", "Ring") cuyas alertas el Modo Puente debe IGNORAR. */
    var bridgeDisabledSources by mutableStateOf<Set<String>>(emptySet())
        private set
    var backgroundPollIntervalSec by mutableIntStateOf(20)
        private set
    var surveillanceOnlyWhenCharging by mutableStateOf(false)
        private set
    var surveillanceScheduleEnabled by mutableStateOf(false)
        private set
    var surveillanceStartMinutes by mutableIntStateOf(22 * 60)
        private set
    var surveillanceEndMinutes by mutableIntStateOf(7 * 60)
        private set

    // Descubrimiento Automático de Cámaras (Zero-Touch)
    var autoAddVerifiedCameras by mutableStateOf(true)
        private set
    var autoRescanOnLaunch by mutableStateOf(true)
        private set

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        amoled = prefs.getBoolean("amoled", true)
        motionClipSeconds = prefs.getInt("motion_clip_seconds", 20)
        scheduleStartMinutes = prefs.getInt("schedule_start", 22 * 60)
        scheduleEndMinutes = prefs.getInt("schedule_end", 6 * 60)
        scheduleSegmentMinutes = prefs.getInt("schedule_segment", 5)
        motionSensitivity = MotionSensitivity.fromId(prefs.getString("motion_sensitivity", "medium"))
        aiDetectionEnabled = prefs.getBoolean("ai_detection_enabled", true)
        aiFilterOnlySmart = prefs.getBoolean("ai_filter_smart_only", false)

        telegramEnabled = prefs.getBoolean("telegram_enabled", false)
        telegramBotToken = prefs.getString("telegram_bot_token", "").orEmpty()
        telegramChatId = prefs.getString("telegram_chat_id", "").orEmpty()

        backgroundSurveillanceEnabled = prefs.getBoolean("bg_surveillance_enabled", true)
        nativePushBridgeEnabled = prefs.getBoolean("native_push_bridge_enabled", false)
        bridgeDisabledSources = prefs.getString("bridge_disabled_sources", "")
            .orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSet()
        backgroundPollIntervalSec = prefs.getInt("bg_poll_interval_sec", 20).coerceIn(10, 120)
        surveillanceOnlyWhenCharging = prefs.getBoolean("surv_only_when_charging", false)
        surveillanceScheduleEnabled = prefs.getBoolean("surv_schedule_enabled", false)
        surveillanceStartMinutes = prefs.getInt("surv_schedule_start", 22 * 60)
        surveillanceEndMinutes = prefs.getInt("surv_schedule_end", 7 * 60)

        autoAddVerifiedCameras = prefs.getBoolean("auto_add_verified_cameras", true)
        autoRescanOnLaunch = prefs.getBoolean("auto_rescan_on_launch", true)
    }

    fun updateAutoAddVerifiedCameras(value: Boolean) {
        autoAddVerifiedCameras = value
        prefs.edit().putBoolean("auto_add_verified_cameras", value).apply()
    }

    fun updateAutoRescanOnLaunch(value: Boolean) {
        autoRescanOnLaunch = value
        prefs.edit().putBoolean("auto_rescan_on_launch", value).apply()
    }

    fun updateTelegramSettings(enabled: Boolean, botToken: String, chatId: String) {
        var cleanToken = botToken.trim().replace("\"", "").replace("'", "")
        if (cleanToken.startsWith("bot", ignoreCase = true)) {
            cleanToken = cleanToken.substring(3).trim()
        }
        val cleanChatId = chatId.trim().replace("\"", "").replace("'", "")

        telegramEnabled = enabled
        telegramBotToken = cleanToken
        telegramChatId = cleanChatId
        prefs.edit()
            .putBoolean("telegram_enabled", enabled)
            .putString("telegram_bot_token", cleanToken)
            .putString("telegram_chat_id", cleanChatId)
            .apply()
    }

    fun updateBackgroundSurveillance(enabled: Boolean) {
        backgroundSurveillanceEnabled = enabled
        prefs.edit().putBoolean("bg_surveillance_enabled", enabled).apply()
    }

    fun updateNativePushBridge(enabled: Boolean) {
        nativePushBridgeEnabled = enabled
        prefs.edit().putBoolean("native_push_bridge_enabled", enabled).apply()
    }

    /** Activa/desactiva, para una app oficial puntual (ej. "V380 Pro", "Ring"), el reenvío del Modo Puente. */
    fun setBridgeSourceEnabled(source: String, enabled: Boolean) {
        bridgeDisabledSources = if (enabled) {
            bridgeDisabledSources - source
        } else {
            bridgeDisabledSources + source
        }
        prefs.edit().putString("bridge_disabled_sources", bridgeDisabledSources.joinToString(",")).apply()
    }

    fun isBridgeSourceEnabled(source: String): Boolean = source !in bridgeDisabledSources

    fun updateBackgroundPollIntervalSec(seconds: Int) {
        backgroundPollIntervalSec = seconds.coerceIn(10, 120)
        prefs.edit().putInt("bg_poll_interval_sec", backgroundPollIntervalSec).apply()
    }

    fun updateSurveillanceOnlyWhenCharging(onlyCharging: Boolean) {
        surveillanceOnlyWhenCharging = onlyCharging
        prefs.edit().putBoolean("surv_only_when_charging", onlyCharging).apply()
    }

    fun updateSurveillanceSchedule(enabled: Boolean, startMinutes: Int, endMinutes: Int) {
        surveillanceScheduleEnabled = enabled
        surveillanceStartMinutes = startMinutes.coerceIn(0, 1439)
        surveillanceEndMinutes = endMinutes.coerceIn(0, 1439)
        prefs.edit()
            .putBoolean("surv_schedule_enabled", enabled)
            .putInt("surv_schedule_start", surveillanceStartMinutes)
            .putInt("surv_schedule_end", surveillanceEndMinutes)
            .apply()
    }

    /** ¿La hora actual cae dentro del horario de vigilancia programado? */
    fun isInsideSurveillanceSchedule(nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (!surveillanceScheduleEnabled) return true // Vigilancia 24/7 si no hay horario
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val start = surveillanceStartMinutes
        val end = surveillanceEndMinutes
        return when {
            start == end -> true
            start < end -> now in start until end
            else -> now >= start || now < end
        }
    }

    fun updateAmoled(value: Boolean) {
        amoled = value
        prefs.edit().putBoolean("amoled", value).apply()
    }

    fun updateMotionClipSeconds(value: Int) {
        motionClipSeconds = value.coerceIn(5, 300)
        prefs.edit().putInt("motion_clip_seconds", motionClipSeconds).apply()
    }

    fun updateMotionSensitivity(value: MotionSensitivity) {
        motionSensitivity = value
        prefs.edit().putString("motion_sensitivity", value.id).apply()
    }

    fun updateAiDetectionEnabled(value: Boolean) {
        aiDetectionEnabled = value
        prefs.edit().putBoolean("ai_detection_enabled", value).apply()
    }

    fun updateAiFilterOnlySmart(value: Boolean) {
        aiFilterOnlySmart = value
        prefs.edit().putBoolean("ai_filter_smart_only", value).apply()
    }

    fun updateSchedule(startMinutes: Int, endMinutes: Int) {
        scheduleStartMinutes = startMinutes.coerceIn(0, 1439)
        scheduleEndMinutes = endMinutes.coerceIn(0, 1439)
        prefs.edit()
            .putInt("schedule_start", scheduleStartMinutes)
            .putInt("schedule_end", scheduleEndMinutes)
            .apply()
    }

    fun updateScheduleSegmentMinutes(value: Int) {
        scheduleSegmentMinutes = value.coerceIn(1, 60)
        prefs.edit().putInt("schedule_segment", scheduleSegmentMinutes).apply()
    }

    /** ¿La hora actual cae dentro de la franja configurada? (soporta franjas que cruzan la medianoche). */
    fun isInsideSchedule(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val start = scheduleStartMinutes
        val end = scheduleEndMinutes
        return when {
            start == end -> true // franja de 24 h
            start < end -> now in start until end
            else -> now >= start || now < end
        }
    }

    fun formatMinutes(total: Int): String = "%02d:%02d".format(total / 60, total % 60)
}
