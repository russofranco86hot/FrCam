package com.frcam.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Un evento de movimiento guardado de forma persistente (sobrevive al reinicio de la app).
 * La foto se guarda como JPEG en disco; aquí se guarda solo la ruta y los metadatos.
 */
@Serializable
data class StoredMotionEvent(
    val id: String,
    val cameraId: String,
    val cameraName: String,
    val timestampMs: Long,
    /** Nombre de [com.frcam.app.ai.AiCategory]: PERSON, PET, VEHICLE, NATURE, OBJECT, GENERAL. */
    val aiCategory: String = "GENERAL",
    val aiLabel: String? = null,
    val motionScorePercent: Float = 0f,
    /** Ruta absoluta del JPEG de la captura en el almacenamiento interno de la app. */
    val snapshotPath: String,
    /** Ruta del GIF animado del momento, si existe. */
    val gifPath: String? = null,
    /** Origen: "local" (detección propia de FrCam), "bridge" (notificación de la app oficial) o "cloud". */
    val source: String = "local"
) {
    val formattedDate: String
        get() = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(timestampMs))

    val formattedTime: String
        get() = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))

    val dayLabel: String
        get() = SimpleDateFormat("EEEE dd/MM", Locale.getDefault()).format(Date(timestampMs))
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
}

/**
 * Historial persistente de eventos de movimiento, propio de FrCam (0 nube, 0 costo).
 *
 * Reemplaza al historial en RAM (que se perdía al reiniciar y se limitaba a 12 eventos):
 * cada captura de movimiento — ya sea detectada por FrCam o interceptada de la app oficial
 * por el Modo Puente — se guarda en disco como JPEG + un índice JSON, y queda navegable por
 * día/hora, filtrable por categoría de IA y reenviable a Telegram.
 */
object MotionEventStore {

    private const val TAG = "MotionEventStore"
    private const val DIR_NAME = "motion_events"
    private const val INDEX_FILE = "events_index.json"
    /** Tope global de eventos guardados; al superarlo se borran los más viejos (y su JPEG/GIF). */
    private const val MAX_EVENTS = 500
    /** Tope de GIFs guardados (pesan más que el JPEG): los eventos más viejos conservan solo la foto. */
    private const val MAX_GIFS = 80

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    @Volatile private var appContext: Context? = null
    @Volatile private var loaded = false

    private val _events = MutableStateFlow<List<StoredMotionEvent>>(emptyList())
    val events: StateFlow<List<StoredMotionEvent>> = _events.asStateFlow()

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        if (loaded) return
        ioScope.launch { loadFromDisk() }
    }

    private fun baseDir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun indexFile(context: Context): File = File(baseDir(context), INDEX_FILE)

    private fun loadFromDisk() {
        val ctx = appContext ?: return
        synchronized(lock) {
            try {
                val idx = indexFile(ctx)
                if (idx.exists()) {
                    val text = idx.readText()
                    val parsed = json.decodeFromString<List<StoredMotionEvent>>(text)
                    // Descartar entradas cuyo JPEG ya no existe (p.ej. limpieza del sistema).
                    val valid = parsed.filter { File(it.snapshotPath).exists() }
                        .sortedByDescending { it.timestampMs }
                    _events.value = valid
                    if (valid.size != parsed.size) persistIndexLocked(ctx, valid)
                }
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo cargar el índice de eventos: ${e.message}")
            } finally {
                loaded = true
            }
        }
    }

    /**
     * Guarda un evento de movimiento. Debe llamarse con una captura ya lista
     * (bytes JPEG preferido; si no, un Bitmap que se comprime acá).
     * Devuelve el evento guardado, o null si no se pudo escribir la foto.
     */
    fun record(
        context: Context,
        cameraId: String,
        cameraName: String,
        timestampMs: Long,
        snapshotJpeg: ByteArray?,
        snapshotBitmap: Bitmap?,
        aiCategory: String = "GENERAL",
        aiLabel: String? = null,
        motionScorePercent: Float = 0f,
        gifPath: String? = null,
        source: String = "local"
    ): StoredMotionEvent? {
        val ctx = context.applicationContext
        if (appContext == null) appContext = ctx
        return try {
            val jpeg = snapshotJpeg ?: snapshotBitmap?.let { bmp ->
                if (bmp.isRecycled) null else ByteArrayOutputStream().also {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, it)
                }.toByteArray()
            }
            if (jpeg == null || jpeg.isEmpty()) return null

            val camDir = File(baseDir(ctx), sanitize(cameraId)).apply { if (!exists()) mkdirs() }
            val fileName = "evt_${timestampMs}_${(0..9999).random()}.jpg"
            val jpegFile = File(camDir, fileName)
            jpegFile.writeBytes(jpeg)

            // Copiar el GIF del momento junto al evento, para que sobreviva a la limpieza de caché
            // y se pueda "reproducir" aunque el original en cacheDir ya se haya borrado.
            val persistentGif = gifPath?.let { gp ->
                val src = File(gp)
                if (src.exists()) {
                    runCatching {
                        val dst = File(camDir, jpegFile.nameWithoutExtension + ".gif")
                        src.copyTo(dst, overwrite = true)
                        dst.absolutePath
                    }.getOrNull()
                } else null
            }

            val event = StoredMotionEvent(
                id = "evt_${cameraId}_${timestampMs}_${jpegFile.name.hashCode()}",
                cameraId = cameraId,
                cameraName = cameraName,
                timestampMs = timestampMs,
                aiCategory = aiCategory,
                aiLabel = aiLabel,
                motionScorePercent = motionScorePercent,
                snapshotPath = jpegFile.absolutePath,
                gifPath = persistentGif,
                source = source
            )

            synchronized(lock) {
                if (!loaded) loadFromDisk()
                val updated = (listOf(event) + _events.value).sortedByDescending { it.timestampMs }
                val pruned = trimGifsLocked(pruneLocked(updated))
                _events.value = pruned
                persistIndexLocked(ctx, pruned)
            }
            event
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo guardar el evento de $cameraName: ${e.message}")
            null
        }
    }

    fun delete(context: Context, eventId: String) {
        val ctx = context.applicationContext
        synchronized(lock) {
            val event = _events.value.firstOrNull { it.id == eventId } ?: return
            deleteFilesOf(event)
            val remaining = _events.value.filterNot { it.id == eventId }
            _events.value = remaining
            persistIndexLocked(ctx, remaining)
        }
    }

    fun clearCamera(context: Context, cameraId: String) {
        val ctx = context.applicationContext
        synchronized(lock) {
            val (toRemove, keep) = _events.value.partition { it.cameraId == cameraId }
            toRemove.forEach { deleteFilesOf(it) }
            _events.value = keep
            persistIndexLocked(ctx, keep)
        }
    }

    fun clearAll(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            _events.value.forEach { deleteFilesOf(it) }
            _events.value = emptyList()
            persistIndexLocked(ctx, emptyList())
        }
    }

    private fun deleteFilesOf(event: StoredMotionEvent) {
        runCatching { File(event.snapshotPath).delete() }
        event.gifPath?.let { runCatching { File(it).delete() } }
    }

    /** Decodifica el JPEG de un evento con submuestreo para miniatura (barato en memoria). */
    fun decodeThumbnail(path: String, sampleSize: Int = 2): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize.coerceAtLeast(1) }
            BitmapFactory.decodeFile(path, opts)
        } catch (_: Exception) {
            null
        }
    }

    private fun pruneLocked(list: List<StoredMotionEvent>): List<StoredMotionEvent> {
        if (list.size <= MAX_EVENTS) return list
        val keep = list.take(MAX_EVENTS)
        list.drop(MAX_EVENTS).forEach { deleteFilesOf(it) }
        return keep
    }

    /** Conserva el GIF solo para los [MAX_GIFS] eventos más recientes; el resto queda con su foto. */
    private fun trimGifsLocked(list: List<StoredMotionEvent>): List<StoredMotionEvent> {
        var gifCount = 0
        return list.map { e ->
            if (e.gifPath == null) {
                e
            } else {
                gifCount++
                if (gifCount <= MAX_GIFS) {
                    e
                } else {
                    runCatching { File(e.gifPath).delete() }
                    e.copy(gifPath = null)
                }
            }
        }
    }

    private fun persistIndexLocked(context: Context, list: List<StoredMotionEvent>) {
        try {
            indexFile(context).writeText(json.encodeToString(list))
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo escribir el índice de eventos: ${e.message}")
        }
    }

    private fun sanitize(s: String): String = s.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(48)
}
