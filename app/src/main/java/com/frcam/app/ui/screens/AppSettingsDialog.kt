package com.frcam.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.frcam.app.BuildConfig
import com.frcam.app.backup.TelegramBackupEngine
import com.frcam.app.data.AppSettings
import com.frcam.app.data.MotionSensitivity
import com.frcam.app.model.CameraConfig
import com.frcam.app.service.CameraNotificationBridgeService
import com.frcam.app.service.CameraSurveillanceService
import com.frcam.app.ui.theme.FrColors
import com.frcam.app.wear.PhoneWearSyncEngine
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppSettingsDialog(
    cameras: List<CameraConfig> = emptyList(),
    onUpdateCamera: (CameraConfig) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var amoled by remember { mutableStateOf(AppSettings.amoled) }
    var motionSeconds by remember { mutableIntStateOf(AppSettings.motionClipSeconds) }
    var startMinutes by remember { mutableIntStateOf(AppSettings.scheduleStartMinutes) }
    var endMinutes by remember { mutableIntStateOf(AppSettings.scheduleEndMinutes) }
    var segmentMinutes by remember { mutableIntStateOf(AppSettings.scheduleSegmentMinutes) }
    var sensitivity by remember { mutableStateOf(AppSettings.motionSensitivity) }
    var aiEnabled by remember { mutableStateOf(AppSettings.aiDetectionEnabled) }
    var aiFilterSmart by remember { mutableStateOf(AppSettings.aiFilterOnlySmart) }

    var autoAddVerified by remember { mutableStateOf(AppSettings.autoAddVerifiedCameras) }
    var autoRescanLaunch by remember { mutableStateOf(AppSettings.autoRescanOnLaunch) }

    var telegramEnabled by remember { mutableStateOf(AppSettings.telegramEnabled) }
    var telegramToken by remember { mutableStateOf(AppSettings.telegramBotToken) }
    var telegramChatId by remember { mutableStateOf(AppSettings.telegramChatId) }
    var isTestingTelegram by remember { mutableStateOf(false) }

    var bgSurveillance by remember { mutableStateOf(AppSettings.backgroundSurveillanceEnabled) }
    var nativeBridgeEnabled by remember { mutableStateOf(AppSettings.nativePushBridgeEnabled) }
    var hasNotifAccess by remember { mutableStateOf(CameraNotificationBridgeService.isNotificationAccessGranted(context)) }

    // Al volver de la pantalla de Ajustes del sistema (donde se otorga el permiso de notificaciones)
    // este diálogo sigue abierto y recupera el foco: refrescar el estado del permiso automáticamente
    // en vez de dejar el aviso "Falta permiso" aunque el usuario ya lo haya concedido.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotifAccess = CameraNotificationBridgeService.isNotificationAccessGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var pollIntervalSec by remember { mutableIntStateOf(AppSettings.backgroundPollIntervalSec) }
    var onlyWhenCharging by remember { mutableStateOf(AppSettings.surveillanceOnlyWhenCharging) }
    var survScheduleEnabled by remember { mutableStateOf(AppSettings.surveillanceScheduleEnabled) }
    var survStartMinutes by remember { mutableIntStateOf(AppSettings.surveillanceStartMinutes) }
    var survEndMinutes by remember { mutableIntStateOf(AppSettings.surveillanceEndMinutes) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    tint = Color(0xFF38BDF8)
                )
                Text("Ajustes Generales", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // SECCIÓN TEMA / APARIENCIA
                Text(
                    text = "Apariencia",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Modo AMOLED (Negro Puro)",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Fondos negros (#000000) por defecto para ahorrar batería en pantallas OLED.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = amoled,
                                onCheckedChange = {
                                    amoled = it
                                    AppSettings.updateAmoled(it)
                                }
                            )
                        }
                    }
                }

                HorizontalDivider()

                // SECCIÓN SENSIBILIDAD Y DETECCIÓN INTELIGENTE
                Text(
                    text = "Sensibilidad de Movimiento (Anti-Hojas)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Nivel de sensibilidad del detector:",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = "Si tienes cámaras en el patio o jardín donde el viento agita ramas y hojas de árboles, elige 'Baja'.",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            MotionSensitivity.entries.forEach { opt ->
                                val isSelected = sensitivity == opt
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            sensitivity = opt
                                            AppSettings.updateMotionSensitivity(opt)
                                        },
                                    color = if (isSelected) Color(0xFF0369A1).copy(alpha = 0.25f) else Color.Transparent,
                                    shape = RoundedCornerShape(8.dp),
                                    border = androidx.compose.foundation.BorderStroke(
                                        width = 1.dp,
                                        color = if (isSelected) Color(0xFF38BDF8) else Color(0xFF334155)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        RadioButton(
                                            selected = isSelected,
                                            onClick = {
                                                sensitivity = opt
                                                AppSettings.updateMotionSensitivity(opt)
                                            }
                                        )
                                        Column {
                                            Text(
                                                text = opt.title,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                color = if (isSelected) Color(0xFF38BDF8) else Color.White
                                            )
                                            Text(
                                                text = opt.description,
                                                fontSize = 10.sp,
                                                color = Color(0xFF94A3B8)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                // SECCIÓN INTELIGENCIA ARTIFICIAL
                Text(
                    text = "Inteligencia Artificial (IA On-Device)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Reconocimiento IA (Personas, Perros, Autos)",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Analiza los cuadros con IA en el teléfono para identificar personas (🚶), mascotas (🐕) o vehículos (🚗) y detallarlo en la notificación.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = aiEnabled,
                                onCheckedChange = {
                                    aiEnabled = it
                                    AppSettings.updateAiDetectionEnabled(it)
                                }
                            )
                        }

                        if (aiEnabled) {
                            HorizontalDivider(color = Color(0xFF334155))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = "Filtrar solo con IA (Anti-falsas alarmas)",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp,
                                        color = Color(0xFF34D399)
                                    )
                                    Text(
                                        text = "Solo notifica si la IA confirma una persona, mascota o vehículo. Silencia completamente hojas agitadas por el viento o sombras.",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = aiFilterSmart,
                                    onCheckedChange = {
                                        aiFilterSmart = it
                                        AppSettings.updateAiFilterOnlySmart(it)
                                    }
                                )
                            }
                        }
                    }
                }

                HorizontalDivider()

                // SECCIÓN CONFIGURACIÓN DE GRABACIÓN
                Text(
                    text = "Configuración de Grabación",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )

                // 1. Grabación por movimiento
                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Duración de clip al detectar movimiento",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = "Tiempo en segundos que graba video en MP4 luego de una detección de movimiento:",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(10, 15, 20, 30, 45, 60).forEach { sec ->
                                FilterChip(
                                    selected = motionSeconds == sec,
                                    onClick = {
                                        motionSeconds = sec
                                        AppSettings.updateMotionClipSeconds(sec)
                                    },
                                    label = { Text("${sec}s", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }

                // 2. Franja horaria programada
                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Grabación en Franja Horaria",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = "Graba de forma continua mientras la hora esté dentro del rango programado:",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Desde", fontSize = 11.sp, color = Color(0xFF94A3B8))
                                Text(
                                    AppSettings.formatMinutes(startMinutes),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = Color(0xFF34D399)
                                )
                            }
                            Text("➜", color = Color(0xFF64748B))
                            Column {
                                Text("Hasta", fontSize = 11.sp, color = Color(0xFF94A3B8))
                                Text(
                                    AppSettings.formatMinutes(endMinutes),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = Color(0xFF34D399)
                                )
                            }
                        }

                        // Presets rápidos de franja horaria
                        Text("Franjas recomendadas:", fontSize = 10.sp, color = Color(0xFF94A3B8))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                Triple("Noche (22:00 a 06:00)", 22 * 60, 6 * 60),
                                Triple("Madrugada (00:00 a 07:00)", 0, 7 * 60),
                                Triple("Jornada (08:00 a 18:00)", 8 * 60, 18 * 60),
                                Triple("24 Horas", 0, 0)
                            ).forEach { (label, s, e) ->
                                val selected = startMinutes == s && endMinutes == e
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        startMinutes = s
                                        endMinutes = e
                                        AppSettings.updateSchedule(s, e)
                                    },
                                    label = { Text(label, fontSize = 10.sp) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Duración de cada archivo de video:",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(2, 5, 10, 15).forEach { min ->
                                FilterChip(
                                    selected = segmentMinutes == min,
                                    onClick = {
                                        segmentMinutes = min
                                        AppSettings.updateScheduleSegmentMinutes(min)
                                        CameraSurveillanceService.startOrUpdate(context)
                                    },
                                    label = { Text("${min} min", fontSize = 10.sp) }
                                )
                            }
                        }
                        Text(
                            text = "Los segmentos MP4 se guardan en Movies/FrCam y se respaldan automáticamente en Telegram al finalizar cada bloque.",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }

                HorizontalDivider()

                // SECCIÓN MODO PUENTE NATIVO (0% BATERÍA — RECOMENDADO SAMSUNG)
                Text(
                    text = "Modo Puente Nativo (0% Batería — Recomendado)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF34D399)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Puente de apps oficiales → Push/Telegram (0% batería)",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = Color(0xFF34D399)
                                )
                                Text(
                                    text = "Usa el sensor interno de la propia cámara (alertas push de V380 Pro, Ring, EZVIZ, Hikvision, Tapo, Reolink, Dahua/Imou, Wyze, eufy, Xiaomi...) y las reenvía a Telegram y/o como notificación de FrCam al celular y al reloj, respetando lo que elegiste para cada cámara — sin mantener FrCam activo ni generar alertas de batería en Samsung.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = nativeBridgeEnabled,
                                onCheckedChange = { enabled ->
                                    hasNotifAccess = CameraNotificationBridgeService.isNotificationAccessGranted(context)
                                    if (enabled && !hasNotifAccess) {
                                        Toast.makeText(
                                            context,
                                            "Activa 'FrCam Puente de Alertas' en la pantalla de permisos que se abrirá ahora.",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        CameraNotificationBridgeService.openNotificationAccessSettings(context)
                                    }
                                    nativeBridgeEnabled = enabled
                                    AppSettings.updateNativePushBridge(enabled)
                                    if (enabled && bgSurveillance) {
                                        // Desactivar automáticamente el sondeo pesado para ahorrar 100% batería
                                        bgSurveillance = false
                                        AppSettings.updateBackgroundSurveillance(false)
                                        CameraSurveillanceService.stop(context)
                                        Toast.makeText(
                                            context,
                                            "✅ Puente 0% batería activado. Se detuvo el sondeo pesado en 2° plano.",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (hasNotifAccess) "✅ Acceso a notificaciones concedido" else "⚠️ Falta permiso de acceso a notificaciones",
                                fontSize = 11.sp,
                                color = if (hasNotifAccess) Color(0xFF34D399) else Color(0xFFF59E0B),
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = {
                                    CameraNotificationBridgeService.openNotificationAccessSettings(context)
                                    hasNotifAccess = CameraNotificationBridgeService.isNotificationAccessGranted(context)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text(if (hasNotifAccess) "Revisar" else "Activar Permiso", fontSize = 11.sp)
                            }
                        }

                        if (nativeBridgeEnabled) {
                            HorizontalDivider(color = Color(0xFF334155))
                            Text(
                                text = "Reenviar alertas de estas apps oficiales:",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            )
                            Text(
                                text = "Si una cámara no es tuya o no querés que el Puente la reenvíe (ej. tenés Ring instalado pero no es una cámara tuya), apagala acá.",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            com.frcam.app.service.CameraNotificationBridgeService.KNOWN_BRIDGE_SOURCES.forEach { source ->
                                var sourceEnabled by remember(source) {
                                    mutableStateOf(AppSettings.isBridgeSourceEnabled(source))
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(source, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                    Switch(
                                        checked = sourceEnabled,
                                        onCheckedChange = {
                                            sourceEnabled = it
                                            AppSettings.setBridgeSourceEnabled(source, it)
                                        },
                                        modifier = Modifier.scale(0.75f)
                                    )
                                }
                            }
                        }
                    }
                }

                // AVISO: causas reales de consumo de batería que el Modo Puente NO tapa.
                // El Puente solo reemplaza la vigilancia por movimiento en 2º plano; la grabación
                // continua por Franja Horaria es una función aparte que sigue grabando video sin
                // parar (decodifica + codifica MP4) pase lo que pase con el Puente.
                val scheduledCameras = cameras.filter { it.autoRecordMode == com.frcam.app.data.AutoRecordMode.SCHEDULE }
                if (scheduledCameras.isNotEmpty() || (nativeBridgeEnabled && bgSurveillance)) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF451A03)),
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.4f))
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Esto va a seguir gastando batería", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFFFBBF24))
                            }

                            if (scheduledCameras.isNotEmpty()) {
                                Text(
                                    text = "${scheduledCameras.size} cámara(s) tienen \"Grabación automática: Franja horaria\". Esa función es independiente del Modo Puente: graba video continuo (sin parar) durante ese horario, y por eso el sistema reporta alto consumo igual.",
                                    fontSize = 11.sp,
                                    color = Color(0xFFFDE68A)
                                )
                                scheduledCameras.forEach { cam ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("📹 ${cam.name}", fontSize = 11.sp, color = Color.White, modifier = Modifier.weight(1f))
                                        TextButton(
                                            onClick = { onUpdateCamera(cam.copy(autoRecordMode = com.frcam.app.data.AutoRecordMode.OFF)) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text("Apagar franja", fontSize = 10.sp)
                                        }
                                    }
                                }
                                if (scheduledCameras.size > 1) {
                                    OutlinedButton(
                                        onClick = { scheduledCameras.forEach { onUpdateCamera(it.copy(autoRecordMode = com.frcam.app.data.AutoRecordMode.OFF)) } },
                                        modifier = Modifier.fillMaxWidth(),
                                        contentPadding = PaddingValues(vertical = 4.dp)
                                    ) {
                                        Text("Apagar franja horaria en las ${scheduledCameras.size} cámaras", fontSize = 11.sp)
                                    }
                                }
                                Text(
                                    text = "Si igual querés grabar automáticamente, usá \"Al detectar movimiento\" en cada cámara (tres puntos › Grabación automática): graba mucho menos porque solo filma cuando hay movimiento real.",
                                    fontSize = 10.sp,
                                    color = Color(0xFFFDE68A)
                                )
                            }

                            if (nativeBridgeEnabled && bgSurveillance) {
                                Text(
                                    text = "⚠️ Además, \"Vigilancia propia en 2° plano\" está prendida junto al Modo Puente: eso vuelve a activar el sondeo pesado. Se recomienda dejar solo una de las dos.",
                                    fontSize = 11.sp,
                                    color = Color(0xFFFDE68A)
                                )
                                OutlinedButton(
                                    onClick = {
                                        bgSurveillance = false
                                        AppSettings.updateBackgroundSurveillance(false)
                                        CameraSurveillanceService.stop(context)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(vertical = 4.dp)
                                ) {
                                    Text("Apagar vigilancia en 2° plano", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                // SECCIÓN DESCUBRIMIENTO AUTOMÁTICO DE CÁMARAS (ZERO-TOUCH)
                Text(
                    text = "Descubrimiento Automático de Cámaras",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Agregar solas las cámaras verificadas",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Al escanear la red, toda cámara con video/credenciales confirmadas (100% verificada) se agrega directo al panel, sin tocar \"Agregar\". Las que solo requieren clave siguen pidiendo confirmación.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = autoAddVerified,
                                onCheckedChange = {
                                    autoAddVerified = it
                                    AppSettings.updateAutoAddVerifiedCameras(it)
                                }
                            )
                        }
                        HorizontalDivider(color = Color(0xFF334155))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Reescanear la red al abrir la app",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Busca cámaras nuevas en el Wi-Fi apenas abres FrCam, sin tener que entrar manualmente al buscador.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = autoRescanLaunch,
                                onCheckedChange = {
                                    autoRescanLaunch = it
                                    AppSettings.updateAutoRescanOnLaunch(it)
                                }
                            )
                        }
                    }
                }

                HorizontalDivider()

                // SECCIÓN VIGILANCIA EN SEGUNDO PLANO
                Text(
                    text = "Vigilancia Propia en 2° Plano (Modo Ahorro)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Sondeo propio de FrCam (sin apps oficiales)",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Si prefieres que FrCam revise las cámaras directamente sin usar las apps oficiales. Consume más batería que el Modo Puente.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = bgSurveillance,
                                onCheckedChange = {
                                    bgSurveillance = it
                                    AppSettings.updateBackgroundSurveillance(it)
                                    if (it) {
                                        CameraSurveillanceService.startOrUpdate(context)
                                    } else {
                                        CameraSurveillanceService.stop(context)
                                    }
                                }
                            )
                        }

                        if (bgSurveillance) {
                            HorizontalDivider(color = Color(0xFF334155))
                            Text(
                                text = "Intervalo de sondeo (mayor = menos batería):",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(10, 15, 20, 30, 60).forEach { sec ->
                                    FilterChip(
                                        selected = pollIntervalSec == sec,
                                        onClick = {
                                            pollIntervalSec = sec
                                            AppSettings.updateBackgroundPollIntervalSec(sec)
                                        },
                                        label = { Text("${sec}s", fontSize = 11.sp) }
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = "Vigilar solo mientras carga",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp
                                    )
                                    Text(
                                        text = "Pausa el sondeo en batería y lo reanuda automáticamente al conectar el cargador.",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = onlyWhenCharging,
                                    onCheckedChange = {
                                        onlyWhenCharging = it
                                        AppSettings.updateSurveillanceOnlyWhenCharging(it)
                                    }
                                )
                            }
                        }

                        HorizontalDivider(color = Color(0xFF334155))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Programar Horario de Vigilancia",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = if (survScheduleEnabled) "Vigilar solo de ${AppSettings.formatMinutes(survStartMinutes)} a ${AppSettings.formatMinutes(survEndMinutes)} hs." else "Vigilancia continua las 24 horas del día.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = survScheduleEnabled,
                                onCheckedChange = {
                                    survScheduleEnabled = it
                                    AppSettings.updateSurveillanceSchedule(it, survStartMinutes, survEndMinutes)
                                }
                            )
                        }
                    }
                }

                HorizontalDivider()

                // SECCIÓN RESPALDO A TELEGRAM
                Text(
                    text = "Respaldo Automático a Telegram",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "Enviar clips GIF a Telegram",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Cada vez que se detecte movimiento, el clip animado se enviará inmediatamente a tu chat o canal privado de Telegram.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = telegramEnabled,
                                onCheckedChange = {
                                    telegramEnabled = it
                                    AppSettings.updateTelegramSettings(it, telegramToken, telegramChatId)
                                }
                            )
                        }

                        OutlinedTextField(
                            value = telegramToken,
                            onValueChange = {
                                telegramToken = it
                                AppSettings.updateTelegramSettings(telegramEnabled, it, telegramChatId)
                            },
                            label = { Text("Token de Bot de Telegram") },
                            placeholder = { Text("123456789:ABCdefGHIjklMNOpqrSTUvwxyz") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = telegramChatId,
                            onValueChange = {
                                telegramChatId = it
                                AppSettings.updateTelegramSettings(telegramEnabled, telegramToken, it)
                            },
                            label = { Text("Chat ID de Telegram") },
                            placeholder = { Text("Ej. 987654321 o -100123456789") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text(
                            text = "💡 Importante: 1) En @BotFather crea tu bot. 2) Abre el chat de tu bot y presiona 'INICIAR' (/start). 3) Obtén tu Chat ID numérico en @userinfobot (solo números, ej. 987654321, no tu @usuario).",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8)
                        )

                        FilledTonalButton(
                            onClick = {
                                if (telegramToken.isBlank() || telegramChatId.isBlank()) {
                                    Toast.makeText(context, "Ingresa primero el Token y el Chat ID", Toast.LENGTH_SHORT).show()
                                    return@FilledTonalButton
                                }
                                isTestingTelegram = true
                                coroutineScope.launch {
                                    val result = TelegramBackupEngine.sendTestMessage(telegramToken, telegramChatId)
                                    isTestingTelegram = false
                                    result.onSuccess { msg ->
                                        telegramEnabled = true
                                        AppSettings.updateTelegramSettings(true, telegramToken, telegramChatId)
                                        Toast.makeText(context, "$msg\n✅ ¡Respaldo a Telegram activado!", Toast.LENGTH_LONG).show()
                                    }.onFailure { err ->
                                        Toast.makeText(context, err.message ?: "Error al conectar con Telegram", Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            enabled = !isTestingTelegram,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color(0xFF0284C7).copy(alpha = 0.25f), contentColor = Color(0xFF38BDF8))
                        ) {
                            if (isTestingTelegram) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Probando conexión...")
                            } else {
                                Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Probar Conexión con Telegram")
                            }
                        }
                    }
                }

                HorizontalDivider()

                // SECCIÓN WEAR OS (RELOJ INTELIGENTE)
                Text(
                    text = "Wear OS (Reloj Inteligente)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Watch,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(24.dp)
                            )
                            Column {
                                Text(
                                    text = "Sincronización con FrCam Wear OS",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Transfiere tus ${cameras.size} cámaras configuradas a tu reloj inteligente Wear OS para verlas juntas o en pantalla completa.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                PhoneWearSyncEngine.syncCamerasToWatch(context, cameras)
                                Toast.makeText(
                                    context,
                                    "Enviando ${cameras.size} cámaras al reloj...",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(imageVector = Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sincronizar cámaras con reloj ahora", fontSize = 12.sp)
                        }
                    }
                }

                HorizontalDivider()

                // SECCIÓN "ACERCA DE"
                Text(
                    text = "Acerca de",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = FrColors.card),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Security,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(24.dp)
                            )
                            Column {
                                Text(
                                    text = "FrCam Monitor Pro",
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp,
                                    color = Color.White
                                )
                                Text(
                                    text = "Versión ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                                    fontSize = 11.sp,
                                    color = Color(0xFF94A3B8)
                                )
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Creador:", fontSize = 12.sp, color = Color(0xFF94A3B8))
                            Text(
                                text = AppSettings.CREATOR,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = Color(0xFF38BDF8)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Protocolos:", fontSize = 12.sp, color = Color(0xFF94A3B8))
                            Text("V380 • Eye4 • Hikvision • Dahua • Ring • ONVIF", fontSize = 11.sp, color = Color(0xFFE2E8F0))
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Almacenamiento:", fontSize = 12.sp, color = Color(0xFF94A3B8))
                            Text("Galería / Pictures / Movies (FrCam)", fontSize = 11.sp, color = Color(0xFFE2E8F0))
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Cerrar")
            }
        }
    )
}
