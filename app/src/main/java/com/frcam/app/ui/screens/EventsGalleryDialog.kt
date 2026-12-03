package com.frcam.app.ui.screens

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.frcam.app.ai.AiCategory
import com.frcam.app.backup.TelegramBackupEngine
import com.frcam.app.data.AppSettings
import com.frcam.app.data.MotionEventStore
import com.frcam.app.data.StoredMotionEvent
import com.frcam.app.ui.theme.FrColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Filtros rápidos tipo app oficial, pero 100% gratis y on-device (ML Kit ya clasificó el evento). */
private enum class EventFilter(val label: String, val emoji: String, val categories: Set<String>) {
    ALL("Todos", "▦", emptySet()),
    PERSON("Persona", "🚶", setOf(AiCategory.PERSON.name)),
    PET("Mascota", "🐕", setOf(AiCategory.PET.name)),
    VEHICLE("Vehículo", "🚗", setOf(AiCategory.VEHICLE.name))
}

/**
 * Galería de Eventos: historial persistente de capturas de movimiento (propio de FrCam + Modo Puente),
 * navegable por día/hora, con filtros de IA gratis y envío a Telegram por evento.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EventsGalleryDialog(
    onDismiss: () -> Unit,
    onSelectCamera: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allEvents by MotionEventStore.events.collectAsState()

    var filter by remember { mutableStateOf(EventFilter.ALL) }
    var query by remember { mutableStateOf("") }
    var sendingId by remember { mutableStateOf<String?>(null) }
    var viewerEvent by remember { mutableStateOf<StoredMotionEvent?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val filtered = remember(allEvents, filter, query) {
        val q = query.trim().lowercase(Locale.getDefault())
        allEvents.filter { ev ->
            (filter == EventFilter.ALL || ev.aiCategory in filter.categories) &&
                (q.isBlank() ||
                    ev.cameraName.lowercase(Locale.getDefault()).contains(q) ||
                    (ev.aiLabel ?: "").lowercase(Locale.getDefault()).contains(q) ||
                    ev.formattedDate.contains(q) ||
                    ev.formattedTime.contains(q))
        }
    }

    // Precalcula, fuera del LazyColumn, qué evento abre un nuevo día (encabezado o null).
    // Hacerlo acá — y no mutando una variable dentro de items{} — evita encabezados erróneos al scrollear.
    val rows = remember(filtered) {
        var last = ""
        filtered.map { ev ->
            val d = ev.dayLabel
            val header = if (d != last) d else null
            last = d
            header to ev
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("Galería de Eventos (${filtered.size})", fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                if (allEvents.isNotEmpty()) {
                    IconButton(onClick = { showClearConfirm = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Borrar todo", tint = Color(0xFFF87171), modifier = Modifier.size(20.dp))
                    }
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Buscador
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Buscar por cámara, etiqueta, fecha u hora", fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions.Default,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))

                // Filtros de IA (gratis, on-device)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EventFilter.entries.forEach { f ->
                        val count = if (f == EventFilter.ALL) allEvents.size else allEvents.count { it.aiCategory in f.categories }
                        FilterChip(
                            selected = filter == f,
                            onClick = { filter = f },
                            label = { Text("${f.emoji} ${f.label}${if (f != EventFilter.ALL) " ($count)" else ""}", fontSize = 11.sp) }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))

                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (allEvents.isEmpty())
                                "Todavía no hay eventos guardados.\n\nApenas una cámara detecte movimiento (o llegue una alerta de la app oficial por el Modo Puente) se guardará aquí la foto con su fecha y hora, y vas a poder reenviarla a Telegram."
                            else "Ningún evento coincide con el filtro.",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8),
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(rows, key = { it.second.id }) { (header, event) ->
                            if (header != null) {
                                Text(
                                    text = header,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF38BDF8),
                                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                                )
                            }
                            EventRow(
                                event = event,
                                isSending = sendingId == event.id,
                                onOpenImage = { viewerEvent = event },
                                onOpenCamera = {
                                    onDismiss()
                                    onSelectCamera(event.cameraId)
                                },
                                onSendTelegram = {
                                    if (!AppSettings.telegramEnabled || AppSettings.telegramBotToken.isBlank() || AppSettings.telegramChatId.isBlank()) {
                                        Toast.makeText(context, "Activá y configurá Telegram en Ajustes › Telegram primero.", Toast.LENGTH_LONG).show()
                                    } else {
                                        sendingId = event.id
                                        scope.launch {
                                            val ok = sendStoredEventToTelegram(event)
                                            Toast.makeText(
                                                context,
                                                if (ok) "✅ Evento enviado a Telegram" else "No se pudo enviar a Telegram",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            sendingId = null
                                        }
                                    }
                                },
                                onDelete = { MotionEventStore.delete(context, event.id) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cerrar") }
        }
    )

    viewerEvent?.let { ev ->
        EventImageViewer(event = ev, onDismiss = { viewerEvent = null })
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("¿Borrar todos los eventos?") },
            text = { Text("Se eliminarán las ${allEvents.size} capturas guardadas en este teléfono. No afecta a la cámara ni a Telegram.") },
            confirmButton = {
                Button(
                    onClick = {
                        MotionEventStore.clearAll(context)
                        showClearConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF87171))
                ) { Text("Borrar todo") }
            },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("Cancelar") } }
        )
    }
}

@Composable
private fun EventRow(
    event: StoredMotionEvent,
    isSending: Boolean,
    onOpenImage: () -> Unit,
    onOpenCamera: () -> Unit,
    onSendTelegram: () -> Unit,
    onDelete: () -> Unit
) {
    var thumb by remember(event.snapshotPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(event.snapshotPath) {
        thumb = withContext(Dispatchers.IO) { MotionEventStore.decodeThumbnail(event.snapshotPath, sampleSize = 2) }
    }
    val category = remember(event.aiCategory) {
        runCatching { AiCategory.valueOf(event.aiCategory) }.getOrDefault(AiCategory.GENERAL)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = FrColors.cardHigh),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0F172A))
                    .clickable { onOpenImage() },
                contentAlignment = Alignment.Center
            ) {
                val t = thumb
                if (t != null) {
                    Image(
                        bitmap = t.asImageBitmap(),
                        contentDescription = "Captura del evento",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = Color(0xFF475569), modifier = Modifier.size(24.dp))
                }
                // Marca ▶ si el evento tiene GIF animado: tocar la miniatura lo reproduce.
                if (event.gifPath != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp)
                            .background(Color(0x99000000), RoundedCornerShape(50))
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = "Tiene GIF",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(event.cameraName, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = "${category.emoji} ${event.aiLabel ?: category.title}",
                    fontSize = 11.sp,
                    color = Color(0xFF34D399),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(event.formattedTime, fontSize = 11.sp, color = Color(0xFF38BDF8))
                    if (event.source == "bridge") {
                        Text("· Puente", fontSize = 9.sp, color = Color(0xFF94A3B8))
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(
                        onClick = onSendTelegram,
                        enabled = !isSending,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(13.dp))
                        }
                        Spacer(Modifier.width(4.dp))
                        Text("Telegram", fontSize = 10.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenCamera,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp)
                    ) { Text("Ver cámara", fontSize = 10.sp) }
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "Borrar", tint = Color(0xFF94A3B8), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun EventImageViewer(event: StoredMotionEvent, onDismiss: () -> Unit) {
    // ¿Hay GIF animado reproducible? (Android 9+ puede animar GIF con ImageDecoder).
    val gifFile = remember(event.gifPath) {
        event.gifPath?.let { File(it) }?.takeIf { it.exists() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P }
    }
    var full by remember(event.snapshotPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(event.snapshotPath, gifFile) {
        if (gifFile == null) {
            full = withContext(Dispatchers.IO) { MotionEventStore.decodeThumbnail(event.snapshotPath, sampleSize = 1) }
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1120)),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(event.cameraName, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color.White)
                        Text(
                            "${event.formattedDate} · ${event.formattedTime}${if (gifFile != null) " · ▶ GIF" else ""}",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Cerrar", tint = Color.White)
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (gifFile != null) {
                    // Reproduce el GIF del momento con ImageDecoder / AnimatedImageDrawable.
                    AndroidView(
                        factory = { ctx ->
                            ImageView(ctx).apply {
                                adjustViewBounds = true
                                runCatching {
                                    // createSource(File) recién existe en API 31; el de ByteBuffer anda desde API 28.
                                    val src = ImageDecoder.createSource(java.nio.ByteBuffer.wrap(gifFile.readBytes()))
                                    val drawable = ImageDecoder.decodeDrawable(src)
                                    setImageDrawable(drawable)
                                    (drawable as? AnimatedImageDrawable)?.start()
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                    )
                } else {
                    val f = full
                    if (f != null) {
                        Image(
                            bitmap = f.asImageBitmap(),
                            contentDescription = "Captura completa",
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                }
            }
        }
    }
}

/** Envía una captura guardada a Telegram reutilizando el JPEG del disco. */
private suspend fun sendStoredEventToTelegram(event: StoredMotionEvent): Boolean = withContext(Dispatchers.IO) {
    try {
        val file = File(event.snapshotPath)
        if (!file.exists()) return@withContext false
        val bytes = file.readBytes()
        val timeStr = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date(event.timestampMs))
        val gif = event.gifPath?.let { File(it) }?.takeIf { it.exists() }
        val res = TelegramBackupEngine.sendMotionAlert(
            botToken = AppSettings.telegramBotToken,
            chatId = AppSettings.telegramChatId,
            cameraName = event.cameraName,
            gifFile = gif,
            snapshot = null,
            aiLabel = event.aiLabel,
            timestampStr = timeStr,
            motionPercent = event.motionScorePercent,
            snapshotJpegBytes = bytes
        )
        res.isSuccess
    } catch (_: Exception) {
        false
    }
}
