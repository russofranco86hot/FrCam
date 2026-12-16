package com.frcam.app.ui.player

import com.frcam.app.ui.theme.FrColors

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Base64
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.OptIn
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.frcam.app.media.CameraAudioPlayer
import com.frcam.app.media.CameraMediaEngine
import com.frcam.app.media.FrameMotionDetector
import com.frcam.app.media.LiveMp4VideoRecorder
import com.frcam.app.data.AppSettings
import com.frcam.app.data.AutoRecordMode
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import com.frcam.app.model.CameraConfig
import com.frcam.app.model.ConnectionMode
import com.frcam.app.model.StreamProtocol
import com.frcam.app.model.TransportMode
import com.frcam.app.protocol.NetworkCameraScanner
import com.frcam.app.protocol.RingCloudClient
import com.frcam.app.protocol.RingJsBridge
import com.frcam.app.protocol.RingLiveSession
import com.frcam.app.protocol.RingWebRtcController
import com.frcam.app.protocol.RingWebRtcHtml
import com.frcam.app.protocol.V380NativeProtocol
import com.frcam.app.protocol.V720StreamEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

enum class StreamState {
    CONNECTING,
    LIVE,
    ERROR
}

/**
 * Handle that allows capturing the current rendered video frame (Bitmap) from any camera player
 * for MP4 video recording, JPEG snapshots, and real-time motion detection.
 */
class CameraFrameCaptureHandle {
    internal var textureViewRef: TextureView? = null
    internal var latestBitmapRef: Bitmap? = null
    @Volatile
    var recordAudioActive: Boolean = false
    private val liveAudioPcmQueue = java.util.concurrent.ConcurrentLinkedQueue<ShortArray>()

    fun offerAudioPcm(pcm: ShortArray) {
        if (!recordAudioActive || pcm.isEmpty()) return
        liveAudioPcmQueue.add(pcm)
        while (liveAudioPcmQueue.size > 80) {
            liveAudioPcmQueue.poll()
        }
    }

    fun pollAudioPcm(): ShortArray? = liveAudioPcmQueue.poll()

    fun clearAudioBuffer() {
        liveAudioPcmQueue.clear()
    }

    /**
     * Devuelve siempre un Bitmap propio (recién creado o copia) que el llamador puede reciclar
     * de forma segura tras dibujarlo (ej. en LiveMp4VideoRecorder, evitando fugas de 500+ MB).
     */
    fun captureOwnedBitmap(targetWidth: Int = 0, targetHeight: Int = 0): Bitmap? {
        val tv = textureViewRef
        if (tv != null && tv.isAvailable) {
            try {
                val bmp = if (targetWidth > 0 && targetHeight > 0) {
                    tv.getBitmap(targetWidth, targetHeight)
                } else {
                    tv.bitmap
                }
                if (bmp != null) return bmp
            } catch (_: Exception) {
            }
        }
        val latest = latestBitmapRef ?: return null
        if (latest.isRecycled) return null
        return try {
            if (targetWidth > 0 && targetHeight > 0) {
                Bitmap.createScaledBitmap(latest, targetWidth, targetHeight, true)
            } else {
                latest.copy(Bitmap.Config.ARGB_8888, false)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun captureCurrentBitmap(targetWidth: Int = 0, targetHeight: Int = 0): Bitmap? {
        val tv = textureViewRef
        if (tv != null && tv.isAvailable) {
            return try {
                if (targetWidth > 0 && targetHeight > 0) {
                    tv.getBitmap(targetWidth, targetHeight)
                } else {
                    tv.bitmap
                }
            } catch (_: Exception) {
                latestBitmapRef
            }
        }
        return latestBitmapRef
    }
}

@OptIn(UnstableApi::class)
@Composable
fun UniversalCameraPlayer(
    camera: CameraConfig,
    useSubStream: Boolean,
    isMuted: Boolean,
    enablePinchZoom: Boolean = true,
    frameCaptureHandle: CameraFrameCaptureHandle? = null,
    onResolutionChanged: ((String) -> Unit)? = null,
    onUpdateCamera: ((CameraConfig) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showAuthDialog by remember { mutableStateOf(false) }
    var authUser by remember(camera.id, camera.username) { mutableStateOf(camera.username.ifBlank { "admin" }) }
    var authPass by remember(camera.id, camera.password) { mutableStateOf(camera.password) }

    if (showAuthDialog) {
        AlertDialog(
            onDismissRequest = { showAuthDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = Color(0xFFF59E0B),
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Credenciales de Cámara", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "La cámara \"${camera.name}\" (${camera.host}) requiere autenticación para transmitir video.",
                        fontSize = 12.sp,
                        color = Color(0xFFCBD5E1)
                    )
                    OutlinedTextField(
                        value = authUser,
                        onValueChange = { authUser = it },
                        label = { Text("Usuario (ej. admin)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = authPass,
                        onValueChange = { authPass = it },
                        label = { Text("Contraseña") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAuthDialog = false
                        val updated = camera.copy(
                            username = authUser.trim(),
                            password = authPass
                        )
                        onUpdateCamera?.invoke(updated)
                    }
                ) {
                    Text("Guardar y Conectar")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showAuthDialog = false }) {
                    Text("Cancelar")
                }
            }
        )
    }

    val internalHandle = remember(camera.id) { frameCaptureHandle ?: CameraFrameCaptureHandle() }
    LaunchedEffect(frameCaptureHandle, internalHandle) {
        if (frameCaptureHandle != null && frameCaptureHandle !== internalHandle) {
            frameCaptureHandle.textureViewRef = internalHandle.textureViewRef
            frameCaptureHandle.latestBitmapRef = internalHandle.latestBitmapRef
        }
    }

    val isV380Native = remember(camera) { camera.isV380NativeProtocol() }
    val isRingNative = remember(camera) { camera.isRingCloudNative() }
    val isV720Native = remember(camera) { camera.isV720NativeProtocol() }
    val isOutsideHome = remember(camera.host) {
        !NetworkCameraScanner.isSameLocalSubnet(camera.host)
    }
    val candidateUrls = remember(camera, useSubStream, isOutsideHome) {
        val list = camera.buildCandidateUrls(useSubStream).toMutableList()
        if (isOutsideHome && camera.remoteHost.isNotBlank()) {
            val remoteCandidate = list.firstOrNull { it.contains(camera.remoteHost) }
            if (remoteCandidate != null) {
                list.remove(remoteCandidate)
                list.add(0, remoteCandidate)
            }
        }
        list
    }
    var candidateIndex by remember(camera.id, useSubStream) { mutableIntStateOf(0) }
    var retryCounter by remember { mutableIntStateOf(0) }
    val activeUrl = candidateUrls.getOrElse(candidateIndex) { camera.buildStreamUrl(useSubStream) }

    val isMjpegHttp = remember(activeUrl, camera.protocol, isV380Native, isRingNative, isV720Native) {
        !isV380Native && !isRingNative && !isV720Native && (
            camera.protocol == StreamProtocol.HTTP_MJPEG ||
                (activeUrl.startsWith("http://", ignoreCase = true) && !activeUrl.endsWith(".m3u8"))
            )
    }

    var scale by remember(camera.id) { mutableFloatStateOf(1f) }
    var offsetX by remember(camera.id) { mutableFloatStateOf(0f) }
    var offsetY by remember(camera.id) { mutableFloatStateOf(0f) }

    // Real-time Motion Detection Loop (Ring-style push notification with image)
    val motionDetector = remember(camera.id) { FrameMotionDetector() }
    var lastMotionBannerTimeMs by remember(camera.id) { mutableLongStateOf(0L) }
    var motionActiveBanner by remember(camera.id) { mutableStateOf(false) }
    var lastMotionAtMs by remember(camera.id) { mutableLongStateOf(0L) }

    // Marca esta cámara como activa en primer plano para que el servicio en segundo plano
    // no compita por el mismo socket/decoder ni dispare falsas alertas por reconexión.
    DisposableEffect(camera.id) {
        CameraMediaEngine.markCameraActiveInForeground(camera.id)
        onDispose {
            CameraMediaEngine.clearCameraActiveInForeground(camera.id)
        }
    }
    LaunchedEffect(camera.id) {
        while (isActive) {
            CameraMediaEngine.markCameraActiveInForeground(camera.id)
            delay(2000L)
        }
    }

    // La detección corre si hay alertas activadas O si la grabación automática depende del movimiento.
    // Las notificaciones solo se envían cuando las alertas están activadas.
    val needsMotionDetection = camera.motionDetectionEnabled || camera.autoRecordMode == AutoRecordMode.MOTION
    LaunchedEffect(camera.id, camera.motionDetectionEnabled, camera.autoRecordMode) {
        motionDetector.reset()
        if (!needsMotionDetection) {
            motionActiveBanner = false
            return@LaunchedEffect
        }
        while (isActive) {
            delay(500L)
            val sharedRef = internalHandle.latestBitmapRef
            val frame = internalHandle.captureCurrentBitmap(640, 360)
            val ownsFrame = frame != null && frame !== sharedRef
            if (frame != null && !frame.isRecycled) {
                try {
                    val motionResult = withContext(Dispatchers.Default) {
                        motionDetector.inspectFrame(
                            context = context,
                            cameraId = camera.id,
                            cameraName = camera.name,
                            frameBitmap = frame,
                            notify = false,
                            sensitivity = AppSettings.motionSensitivity
                        )
                    }
                    if (motionResult.isTriggered) {
                        lastMotionBannerTimeMs = System.currentTimeMillis()
                        lastMotionAtMs = lastMotionBannerTimeMs
                        motionActiveBanner = true

                        if (camera.motionDetectionEnabled) {
                            val triggerFrame = frame.copy(Bitmap.Config.ARGB_8888, false)
                            val preFrames = motionResult.validPreFrames
                            val aiResult = motionResult.aiResult
                            val pct = motionResult.percent

                            launch(Dispatchers.Default) {
                                val burstList = mutableListOf<Bitmap>()
                                burstList.addAll(preFrames)
                                burstList.add(triggerFrame)

                                // Capturar 5 cuadros posteriores espaciados 220ms para capturar el movimiento real fluido
                                for (step in 1..5) {
                                    delay(220L)
                                    val curShared = internalHandle.latestBitmapRef
                                    val postFrame = internalHandle.captureCurrentBitmap(640, 360)
                                    val ownsPost = postFrame != null && postFrame !== curShared
                                    if (postFrame != null && !postFrame.isRecycled) {
                                        if (!CameraMediaEngine.isBlackOrEmptyFrame(postFrame)) {
                                            burstList.add(postFrame.copy(Bitmap.Config.ARGB_8888, false))
                                        }
                                        if (ownsPost && !postFrame.isRecycled) postFrame.recycle()
                                    }
                                }

                                try {
                                    CameraMediaEngine.notifyMotionDetected(
                                        context = context,
                                        cameraId = camera.id,
                                        cameraName = camera.name,
                                        motionPercent = pct,
                                        rawBitmap = triggerFrame,
                                        burstFrames = burstList,
                                        aiDetection = aiResult,
                                        notifyPush = camera.notifyPushOnMotion,
                                        notifyTelegram = camera.notifyTelegramOnMotion
                                    )
                                } finally {
                                    burstList.forEach { bmp ->
                                        runCatching { if (!bmp.isRecycled) bmp.recycle() }
                                    }
                                }
                            }
                        } else {
                            motionResult.validPreFrames.forEach { bmp ->
                                runCatching { if (!bmp.isRecycled) bmp.recycle() }
                            }
                        }
                    }
                } finally {
                    if (ownsFrame && !frame.isRecycled) {
                        runCatching { frame.recycle() }
                    }
                }
            }
            if (motionActiveBanner && (System.currentTimeMillis() - lastMotionBannerTimeMs) > 4000L) {
                motionActiveBanner = false
            }
        }
    }

    // Grabación automática (al detectar movimiento o en franja horaria) a Galería: Movies/FrCam + Telegram
    val autoRecorder = remember(camera.id) { LiveMp4VideoRecorder(context, camera.name) }
    LaunchedEffect(camera.id, camera.autoRecordMode) {
        val mode = camera.autoRecordMode
        if (mode != AutoRecordMode.MOTION && mode != AutoRecordMode.SCHEDULE) return@LaunchedEffect
        val captionLabel = if (mode == AutoRecordMode.SCHEDULE) {
            "Grabación Continua (Franja Horaria)"
        } else {
            "Clip de Movimiento"
        }
        var segmentStartMs = 0L
        try {
            while (isActive) {
                val now = System.currentTimeMillis()
                val wantRecording = when (mode) {
                    AutoRecordMode.MOTION -> lastMotionAtMs > 0L &&
                        now - lastMotionAtMs <= AppSettings.motionClipSeconds * 1000L
                    else -> AppSettings.isInsideSchedule(now)
                }
                if (wantRecording && !autoRecorder.isRecording) {
                    // Solo se arranca si ya hay video real en pantalla
                    if (internalHandle.captureCurrentBitmap(320, 180) != null) {
                        if (autoRecorder.startRecording(this, { internalHandle.captureCurrentBitmap(1280, 720) }, {})) {
                            segmentStartMs = now
                        }
                    }
                } else if (autoRecorder.isRecording) {
                    val segmentExpired = mode == AutoRecordMode.SCHEDULE &&
                        now - segmentStartMs >= AppSettings.scheduleSegmentMinutes * 60_000L
                    if (!wantRecording || segmentExpired) {
                        withContext(Dispatchers.IO) {
                            autoRecorder.stopAndSaveToGallery(
                                sendToTelegram = true,
                                captionLabel = captionLabel
                            )
                        }
                        segmentStartMs = 0L
                    }
                }
                delay(1000L)
            }
        } finally {
            if (autoRecorder.isRecording) {
                val elapsed = if (segmentStartMs > 0L) System.currentTimeMillis() - segmentStartMs else 0L
                withContext(NonCancellable) {
                    autoRecorder.stopAndSaveToGallery(
                        sendToTelegram = elapsed >= 2000L,
                        captionLabel = captionLabel
                    )
                }
            }
        }
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .background(FrColors.deepest)
            .then(
                if (enablePinchZoom) {
                    Modifier.pointerInput(camera.id) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (scale * zoom).coerceIn(1f, 5f)
                            scale = newScale
                            if (newScale > 1.01f) {
                                offsetX = (offsetX + pan.x).coerceIn(-600f, 600f)
                                offsetY = (offsetY + pan.y).coerceIn(-600f, 600f)
                            } else {
                                offsetX = 0f
                                offsetY = 0f
                            }
                        }
                    }
                } else Modifier
            )
    ) {
        when {
            isRingNative -> {
                RingCloudStreamSurface(
                    camera = camera,
                    isMuted = isMuted,
                    retryKey = retryCounter,
                    captureHandle = internalHandle,
                    onResolution = { res -> onResolutionChanged?.invoke(res) },
                    onManualRetry = { retryCounter++ },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY
                        )
                )
            }
            isV380Native -> {
                V380HardwareStreamSurface(
                    camera = camera,
                    useSubStream = useSubStream,
                    isMuted = isMuted,
                    retryKey = retryCounter,
                    captureHandle = internalHandle,
                    onResolution = { res -> onResolutionChanged?.invoke(res) },
                    onManualRetry = { retryCounter++ },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY
                        )
                )
            }
            isV720Native -> {
                V720HardwareStreamSurface(
                    camera = camera,
                    retryKey = retryCounter,
                    captureHandle = internalHandle,
                    onResolution = { res -> onResolutionChanged?.invoke(res) },
                    onManualRetry = { retryCounter++ },
                    onOpenAuth = { showAuthDialog = true },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY
                        )
                )
            }
            isMjpegHttp -> {
                MjpegStreamSurface(
                    streamUrl = activeUrl,
                    username = camera.username,
                    password = camera.password,
                    retryKey = retryCounter,
                    captureHandle = internalHandle,
                    onResolution = { res -> onResolutionChanged?.invoke(res) },
                    onErrorNextCandidate = {
                        if (candidateIndex + 1 < candidateUrls.size) {
                            candidateIndex++
                        }
                    },
                    onManualRetry = {
                        candidateIndex = 0
                        retryCounter++
                    },
                    onOpenAuth = { showAuthDialog = true },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY
                        )
                )
            }
            else -> {
                ExoRtspStreamSurface(
                    streamUrl = activeUrl,
                    forceTcp = camera.transportMode != TransportMode.UDP,
                    isMuted = isMuted,
                    retryKey = retryCounter,
                    captureHandle = internalHandle,
                    onResolution = { res -> onResolutionChanged?.invoke(res) },
                    onErrorNextCandidate = {
                        if (candidateIndex + 1 < candidateUrls.size) {
                            candidateIndex++
                        }
                    },
                    onManualRetry = {
                        candidateIndex = 0
                        retryCounter++
                    },
                    onOpenAuth = { showAuthDialog = true },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY
                        )
                )
            }
        }

        // Motion Detected Live Alert Badge
        if (motionActiveBanner) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .background(Color(0xFFDC2626).copy(alpha = 0.90f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.NotificationsActive,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "MOVIMIENTO DETECTADO",
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }

        if (scale > 1.08f) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Zoom ${"%.1f".format(scale)}x",
                    color = Color(0xFF38BDF8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

private fun overlayLiveTimestamp(src: Bitmap, timestampStr: String, cameraLabel: String): Bitmap {
    return try {
        val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(bmp)
        val fontSize = (bmp.height * 0.038f).coerceIn(16f, 32f)
        val paint = Paint().apply {
            color = android.graphics.Color.WHITE
            textSize = fontSize
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            isAntiAlias = true
            setShadowLayer(4f, 2f, 2f, android.graphics.Color.BLACK)
        }
        val bgPaint = Paint().apply {
            color = android.graphics.Color.argb(170, 10, 15, 25)
            style = Paint.Style.FILL
        }

        val text = "$timestampStr | $cameraLabel"
        val textWidth = paint.measureText(text)
        val marginX = bmp.width * 0.02f
        val marginY = bmp.height * 0.03f

        canvas.drawRoundRect(
            marginX - 8f,
            marginY - 6f,
            marginX + textWidth + 16f,
            marginY + fontSize + 10f,
            8f,
            8f,
            bgPaint
        )
        canvas.drawText(text, marginX, marginY + fontSize, paint)
        bmp
    } catch (_: Exception) {
        src
    }
}

@Composable
private fun RingCloudStreamSurface(
    camera: CameraConfig,
    isMuted: Boolean,
    retryKey: Int,
    captureHandle: CameraFrameCaptureHandle,
    onResolution: (String) -> Unit,
    onManualRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    var rawFrame by remember(camera.id, retryKey) { mutableStateOf<Bitmap?>(null) }
    var currentFrame by remember(camera.id, retryKey) { mutableStateOf<Bitmap?>(null) }
    var streamState by remember(camera.id, retryKey) { mutableStateOf(StreamState.CONNECTING) }
    var statusText by remember(camera.id, retryKey) { mutableStateOf("Conectando con Ring…") }
    var rtcTicket by remember(camera.id, retryKey) { mutableStateOf<String?>(null) }
    var rtcLive by remember(camera.id, retryKey) { mutableStateOf(false) }
    var rtcError by remember(camera.id, retryKey) { mutableStateOf<String?>(null) }

    // Reloj en vivo (un único timestamp en pantalla)
    var liveClockMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(camera.id) {
        while (isActive) {
            liveClockMs = System.currentTimeMillis()
            delay(1000L)
        }
    }
    val liveTimestampStr = remember(liveClockMs) {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(liveClockMs))
    }

    LaunchedEffect(rawFrame) {
        val rf = rawFrame ?: return@LaunchedEffect
        currentFrame = rf
        captureHandle.latestBitmapRef = rf
    }

    // Reenviar audio PCM 8kHz de Ring al grabador cuando el usuario graba clip con audio para Telegram
    LaunchedEffect(camera.id, camera.deviceId) {
        val doorbotId = camera.deviceId.trim().filter(Char::isDigit).toLongOrNull() ?: 0L
        if (doorbotId <= 0L) return@LaunchedEffect
        while (isActive) {
            if (captureHandle.recordAudioActive) {
                val bytes = RingCloudClient.pollAudioChunk(doorbotId)
                if (bytes != null && bytes.size >= 2) {
                    val samples = ShortArray(bytes.size / 2)
                    for (i in samples.indices) {
                        samples[i] = ((bytes[i * 2].toInt() and 0xFF) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
                    }
                    captureHandle.offerAudioPcm(samples)
                } else {
                    delay(20L)
                }
            } else {
                delay(150L)
            }
        }
    }

    LaunchedEffect(camera.id, camera.deviceId, retryKey) {
        val doorbotId = camera.deviceId.trim().filter(Char::isDigit).toLongOrNull() ?: 0L
        if (doorbotId <= 0L) {
            streamState = StreamState.ERROR
            statusText = "ID de timbre/cámara Ring inválido"
            return@LaunchedEffect
        }

        // 1. Foto inmediata (mientras se negocia el video)
        RingCloudClient.fetchDeviceSnapshotWithMeta(doorbotId)?.let {
            rawFrame = it.bitmap
            onResolution("${it.bitmap.width}x${it.bitmap.height}")
            streamState = StreamState.LIVE
        }

        // 2. Despertar cámara + ticket WebRTC (video/audio en tiempo real)
        RingCloudClient.wakeLiveStream(doorbotId)
        statusText = "Solicitando sesión en vivo a Ring…"
        val ticket = RingCloudClient.requestSignalingTicket()
        if (ticket != null) {
            rtcTicket = ticket
            statusText = "Negociando video en vivo…"
        } else {
            rtcError = RingCloudClient.lastTicketError
            statusText = "Sin video en vivo: ${RingCloudClient.lastTicketError}"
        }

        // 3. Mientras no haya video en vivo, refrescar la foto
        while (isActive && !rtcLive) {
            RingCloudClient.fetchDeviceSnapshotWithMeta(doorbotId)?.let {
                rawFrame = it.bitmap
                streamState = StreamState.LIVE
            }
            RingCloudClient.triggerSnapshotUpdate(doorbotId)
            delay(2500L)
        }
    }

    Box(modifier = modifier) {
        // Capa base: última imagen conocida (nunca pantalla gris/negra)
        currentFrame?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Ring",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Capa WebRTC: transparente hasta que llega el primer cuadro de video
        val ticket = rtcTicket
        if (ticket != null && rtcError == null) {
            RingWebRtcLayer(
                camera = camera,
                ticket = ticket,
                isMuted = isMuted,
                onLive = { res ->
                    rtcLive = true
                    streamState = StreamState.LIVE
                    statusText = "En vivo"
                    onResolution("$res (Ring en vivo)")
                },
                onStatus = { if (!rtcLive) statusText = it },
                onError = { err ->
                    rtcError = err
                    rtcLive = false
                    statusText = err
                },
                onFrame = { bmp -> rawFrame = bmp },
                modifier = Modifier.fillMaxSize()
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .background(Color(0xD0000000), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(if (rtcLive) Color(0xFF22C55E) else Color(0xFFF59E0B), CircleShape)
            )
            Text(
                text = "${if (rtcLive) "LIVE" else "FOTO"} • $liveTimestampStr",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
            )
        }

        if (!rtcLive) {
            Text(
                text = statusText,
                color = Color.White,
                fontSize = 10.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .background(Color(0xB0000000), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
            if (rtcError != null) {
                FilledTonalButton(
                    onClick = onManualRetry,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) { Text("Reintentar", fontSize = 11.sp) }
            }
        }

        if (currentFrame == null) {
            StreamOverlayState(
                streamState = streamState,
                streamUrl = "Ring Cloud (${camera.deviceId})",
                errorMessage = statusText,
                onRetry = onManualRetry
            )
        }
    }
}

@Composable
private fun RingWebRtcLayer(
    camera: CameraConfig,
    ticket: String,
    isMuted: Boolean,
    onLive: (String) -> Unit,
    onStatus: (String) -> Unit,
    onError: (String) -> Unit,
    onFrame: (Bitmap) -> Unit,
    modifier: Modifier = Modifier
) {
    val doorbotId = camera.deviceId.trim().filter(Char::isDigit).toLongOrNull() ?: 0L
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var webViewRef by remember(ticket) { mutableStateOf<WebView?>(null) }
    val currentOnLive by rememberUpdatedState(onLive)
    val currentOnStatus by rememberUpdatedState(onStatus)
    val currentOnError by rememberUpdatedState(onError)
    val currentOnFrame by rememberUpdatedState(onFrame)

    val session = remember(ticket) {
        RingLiveSession(
            doorbotId = doorbotId,
            ticket = ticket,
            onStatus = { s -> mainHandler.post { currentOnStatus(s) } },
            onAnswer = { sdp -> webViewRef?.let { RingWebRtcController.deliverAnswer(it, sdp) } },
            onRemoteIce = { c, i -> webViewRef?.let { RingWebRtcController.deliverIce(it, c, i) } },
            onFailed = { e -> mainHandler.post { currentOnError(e) } }
        )
    }

    LaunchedEffect(isMuted) { RingWebRtcController.setSpeakerMuted(isMuted) }

    DisposableEffect(session) {
        session.connect()
        onDispose {
            RingWebRtcController.unregister(camera.id)
            session.close()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.domStorageEnabled = true
                webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(request: PermissionRequest?) {
                        request?.let { r -> mainHandler.post { r.grant(r.resources) } }
                    }
                }
                webViewClient = WebViewClient()
                addJavascriptInterface(
                    RingJsBridge(
                        doorbotId = doorbotId,
                        session = session,
                        liveCb = { res -> mainHandler.post { currentOnLive(res) } },
                        statusCb = { s -> mainHandler.post { currentOnStatus(s) } },
                        failCb = { e -> mainHandler.post { currentOnError(e) } },
                        frameCb = { bmp ->
                            RingCloudClient.updateLiveFrame(doorbotId, bmp)
                            mainHandler.post { currentOnFrame(bmp) }
                        }
                    ),
                    "AndroidRing"
                )
                RingWebRtcController.register(camera.id, this)
                webViewRef = this
                loadDataWithBaseURL(
                    "https://app.frcam.local/",
                    RingWebRtcHtml.build(isMuted),
                    "text/html",
                    "UTF-8",
                    null
                )
            }
        }
    )
}

@Composable
private fun V380HardwareStreamSurface(
    camera: CameraConfig,
    useSubStream: Boolean,
    isMuted: Boolean,
    retryKey: Int,
    captureHandle: CameraFrameCaptureHandle,
    onResolution: (String) -> Unit,
    onManualRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val audioPlayer = remember(camera.id) { CameraAudioPlayer(8000) }

    LaunchedEffect(isMuted) {
        audioPlayer.setMuted(isMuted)
    }

    var streamState by remember(camera.id, camera.password, useSubStream, retryKey) {
        mutableStateOf(StreamState.CONNECTING)
    }
    var statusDetail by remember(camera.id, camera.password, useSubStream, retryKey) {
        mutableStateOf("Resolviendo cámara V380 (${camera.deviceId.ifBlank { camera.host }})...")
    }
    var activeSurface by remember { mutableStateOf<Surface?>(null) }

    LaunchedEffect(camera.id, camera.deviceId, camera.host, camera.password, useSubStream, retryKey, activeSurface) {
        val surface = activeSurface ?: return@LaunchedEffect
        if (!surface.isValid) return@LaunchedEffect

        audioPlayer.resetDecoderState()
        streamState = StreamState.CONNECTING
        statusDetail = "Conectando túnel V380..."

        var codec: MediaCodec? = null
        var configuredIsH265: Boolean? = null
        val bufferInfo = MediaCodec.BufferInfo()
        var ptsUs = 0L

        // Reconexión automática y silenciosa: al cambiar de grilla a pantalla completa (o viceversa)
        // la sesión anterior del mismo dispositivo V380 a veces tarda un instante en liberarse del
        // lado de la cámara/relevo (acepta una sola sesión activa por vez), y el primer intento nuevo
        // puede fallar con "Read timed out" aunque la cámara esté perfectamente disponible. En vez de
        // obligar al usuario a tocar "Reintentar", reintentamos solos unas pocas veces con backoff
        // antes de mostrar el error. Si llegamos a ver video (reachedLive), reseteamos el contador de
        // intentos: un corte después de haber andado bien merece su propio cupo de reintentos.
        var consecutiveFailedAttempts = 0
        val maxAutoRetries = 3
        // Si el stream pedido (normalmente HD en pantalla completa) nunca llega a verse después de
        // agotar los reintentos, algunas cámaras V380 (sobre todo por relevo en la nube, que a veces
        // solo banca la calidad liviana) jamás van a responder a esa calidad puntual, aunque la cámara
        // esté online y la grilla (que pide la calidad liviana) ande perfecto. En vez de insistir para
        // siempre con un stream que esa cámara no entrega, degradamos UNA vez a calidad liviana con su
        // propio cupo de reintentos: mejor ver video en baja que un cartel de error.
        var effectiveUseSubStream = useSubStream
        var didDowngrade = false

        fun ensureDecoder(isH265: Boolean, width: Int, height: Int): MediaCodec? {
            if (codec != null && configuredIsH265 == isH265) return codec
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {
            }
            return try {
                val mime = if (isH265) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
                val format = MediaFormat.createVideoFormat(mime, width, height)
                val newCodec = MediaCodec.createDecoderByType(mime)
                newCodec.configure(format, surface, null, 0)
                newCodec.start()
                codec = newCodec
                configuredIsH265 = isH265
                newCodec
            } catch (_: Exception) {
                null
            }
        }

        try {
            while (isActive) {
                var reachedLiveThisAttempt = false
                var lastErrorMsg = "Error de conexión"

                val isOutsideHome = !NetworkCameraScanner.isSameLocalSubnet(camera.host)
                val preferCloudRelay = camera.connectionMode == ConnectionMode.CLOUD_DEVICE_ID ||
                    (camera.connectionMode == ConnectionMode.HYBRID_AUTO && isOutsideHome)

                V380NativeProtocol.runLiveStreamSession(
                    cameraId = camera.id,
                    deviceIdStr = camera.deviceId,
                    hostIp = camera.host,
                    port = camera.rtspPort,
                    username = camera.username,
                    password = camera.password,
                    preferCloud = preferCloudRelay,
                    hdQuality = !effectiveUseSubStream,
                    scope = this,
                    onStatus = { msg ->
                        statusDetail = msg
                    },
                    onResolution = { w, h, isH265 ->
                        reachedLiveThisAttempt = true
                        consecutiveFailedAttempts = 0
                        val codecName = if (isH265) "H.265" else "H.264"
                        val downgradeNote = if (didDowngrade) " · Calidad reducida (HD no disponible)" else ""
                        onResolution("${w}x${h} ($codecName)$downgradeNote")
                    },
                    onVideoNalFrame = { nalBytes, isH265 ->
                        val dec = ensureDecoder(isH265, 1280, 720) ?: return@runLiveStreamSession
                        try {
                            val inIndex = dec.dequeueInputBuffer(15_000L)
                            if (inIndex >= 0) {
                                val inputBuffer = dec.getInputBuffer(inIndex)
                                if (inputBuffer != null) {
                                    inputBuffer.clear()
                                    inputBuffer.put(nalBytes, 0, nalBytes.size.coerceAtMost(inputBuffer.capacity()))
                                    ptsUs += 40_000L
                                    dec.queueInputBuffer(inIndex, 0, nalBytes.size.coerceAtMost(inputBuffer.capacity()), ptsUs, 0)
                                }
                            }

                            var outIndex = dec.dequeueOutputBuffer(bufferInfo, 10_000L)
                            while (outIndex >= 0) {
                                dec.releaseOutputBuffer(outIndex, true)
                                if (streamState != StreamState.LIVE) {
                                    streamState = StreamState.LIVE
                                }
                                outIndex = dec.dequeueOutputBuffer(bufferInfo, 0L)
                            }
                        } catch (_: Exception) {
                        }
                    },
                    onAudioPacket = { audioBytes, packetType ->
                        // 0x1A = V380 Pro PCMA (G.711 A-law descifrado AES-ECB); 0x16 = V380 legacy IMA-ADPCM
                        val pcmTap: ((ShortArray) -> Unit)? = if (captureHandle.recordAudioActive) {
                            { pcm -> captureHandle.offerAudioPcm(pcm) }
                        } else null
                        audioPlayer.playV380AudioFrame(audioBytes, packetType, onDecodedPcm = pcmTap)
                    },
                    onError = { errMsg ->
                        lastErrorMsg = errMsg
                    }
                )

                if (!isActive) break

                if (consecutiveFailedAttempts < maxAutoRetries) {
                    // Reintento silencioso: no tocamos streamState (sigue en CONNECTING o LIVE-recién-cortado)
                    // para no parpadear a pantalla de error si se va a recuperar solo en 1-2 segundos.
                    consecutiveFailedAttempts++
                    statusDetail = "Reconectando con la cámara V380 (intento $consecutiveFailedAttempts)..."
                    delay((900L * consecutiveFailedAttempts).coerceAtMost(3000L))
                } else if (!effectiveUseSubStream && !didDowngrade) {
                    // Se agotaron los reintentos pidiendo HD sin ver un solo cuadro: esta cámara
                    // (vía relevo en la nube, lo más común) no está entregando esa calidad. Bajar a
                    // la calidad liviana (la misma que ya funciona en la grilla) con su propio cupo
                    // de reintentos, en vez de rendirse con un cartel de error.
                    didDowngrade = true
                    effectiveUseSubStream = true
                    consecutiveFailedAttempts = 0
                    statusDetail = "La calidad HD no respondió; probando calidad reducida..."
                    delay(500L)
                } else {
                    streamState = StreamState.ERROR
                    statusDetail = if (didDowngrade) {
                        "$lastErrorMsg (tampoco respondió en calidad reducida)"
                    } else {
                        lastErrorMsg
                    }
                    break
                }
            }
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {
            }
        }
    }

    DisposableEffect(camera.id) {
        onDispose {
            try {
                audioPlayer.release()
                captureHandle.textureViewRef = null
                activeSurface?.release()
            } catch (_: Exception) {
            }
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    captureHandle.textureViewRef = this
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            activeSurface = Surface(st)
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            activeSurface?.release()
                            activeSurface = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            update = { tv ->
                captureHandle.textureViewRef = tv
            },
            modifier = Modifier.fillMaxSize()
        )

        StreamOverlayState(
            streamState = streamState,
            streamUrl = "V380 ${camera.displayAddressLabel()}",
            errorMessage = statusDetail,
            onRetry = onManualRetry
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ExoRtspStreamSurface(
    streamUrl: String,
    forceTcp: Boolean,
    isMuted: Boolean,
    retryKey: Int,
    captureHandle: CameraFrameCaptureHandle,
    onResolution: (String) -> Unit,
    onErrorNextCandidate: () -> Unit,
    onManualRetry: () -> Unit,
    onOpenAuth: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var streamState by remember(streamUrl, retryKey) { mutableStateOf(StreamState.CONNECTING) }
    var errorMessage by remember(streamUrl, retryKey) { mutableStateOf("") }

    val exoPlayer = remember(context) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(450, 2200, 200, 350)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            .build()
    }

    LaunchedEffect(isMuted) {
        exoPlayer.volume = if (isMuted) 0f else 1f
    }

    DisposableEffect(exoPlayer, streamUrl, forceTcp, retryKey) {
        streamState = StreamState.CONNECTING
        errorMessage = ""

        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> streamState = StreamState.LIVE
                    Player.STATE_BUFFERING -> {
                        if (streamState != StreamState.LIVE) streamState = StreamState.CONNECTING
                    }
                    Player.STATE_ENDED -> {
                        if (streamUrl.contains(".mp4", ignoreCase = true) || streamUrl.contains("amazonaws.com", ignoreCase = true)) {
                            exoPlayer.seekTo(0)
                            exoPlayer.play()
                        } else {
                            streamState = StreamState.ERROR
                            errorMessage = "Flujo finalizado por la cámara"
                        }
                    }
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    onResolution("${videoSize.width}x${videoSize.height}")
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                streamState = StreamState.ERROR
                val detail = error.localizedMessage ?: "Error RTSP (${error.errorCodeName})"
                val isAuth = detail.contains("401", ignoreCase = true) || detail.contains("Unauthorized", ignoreCase = true) || detail.contains("Auth", ignoreCase = true)
                errorMessage = if (isAuth) "Error 401: Contraseña incorrecta o requerida" else detail
                onErrorNextCandidate()
            }
        }

        exoPlayer.addListener(listener)

        val mediaItem = MediaItem.fromUri(streamUrl)
        if (streamUrl.startsWith("rtsp://", ignoreCase = true)) {
            val rtspSource = RtspMediaSource.Factory()
                .setForceUseRtpTcp(forceTcp)
                .setTimeoutMs(4500L)
                .createMediaSource(mediaItem)
            exoPlayer.setMediaSource(rtspSource)
        } else {
            exoPlayer.setMediaItem(mediaItem)
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true

        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.stop()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            captureHandle.textureViewRef = null
            exoPlayer.release()
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    captureHandle.textureViewRef = this
                    exoPlayer.setVideoTextureView(this)
                }
            },
            update = { textureView ->
                captureHandle.textureViewRef = textureView
                exoPlayer.setVideoTextureView(textureView)
            },
            modifier = Modifier.fillMaxSize()
        )

        StreamOverlayState(
            streamState = streamState,
            streamUrl = streamUrl,
            errorMessage = errorMessage,
            onRetry = onManualRetry,
            onOpenAuth = onOpenAuth
        )
    }
}

@Composable
private fun MjpegStreamSurface(
    streamUrl: String,
    username: String,
    password: String,
    retryKey: Int,
    captureHandle: CameraFrameCaptureHandle,
    onResolution: (String) -> Unit,
    onErrorNextCandidate: () -> Unit,
    onManualRetry: () -> Unit,
    onOpenAuth: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var currentFrame by remember(streamUrl, retryKey) { mutableStateOf<Bitmap?>(null) }
    var streamState by remember(streamUrl, retryKey) { mutableStateOf(StreamState.CONNECTING) }
    var errorMessage by remember(streamUrl, retryKey) { mutableStateOf("") }

    LaunchedEffect(streamUrl, retryKey) {
        streamState = StreamState.CONNECTING
        errorMessage = ""
        withContext(Dispatchers.IO) {
            try {
                val conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 6000
                    requestMethod = "GET"
                    if (username.isNotBlank()) {
                        val auth = Base64.encodeToString("$username:$password".toByteArray(), Base64.NO_WRAP)
                        setRequestProperty("Authorization", "Basic $auth")
                    }
                }
                conn.connect()
                if (conn.responseCode !in 200..299) {
                    if (conn.responseCode == 401) {
                        throw Exception("Error 401: Requiere contraseña")
                    }
                    throw Exception("HTTP ${conn.responseCode}")
                }

                val input = BufferedInputStream(conn.inputStream, 16384)
                val buffer = ByteArrayOutputStream(65536)
                var prevByte = -1
                var capturingFrame = false

                while (isActive) {
                    val b = input.read()
                    if (b == -1) break

                    if (!capturingFrame) {
                        if (prevByte == 0xFF && b == 0xD8) {
                            capturingFrame = true
                            buffer.reset()
                            buffer.write(0xFF)
                            buffer.write(0xD8)
                        }
                    } else {
                        buffer.write(b)
                        if (prevByte == 0xFF && b == 0xD9) {
                            val jpegBytes = buffer.toByteArray()
                            val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
                            if (bmp != null) {
                                if (currentFrame == null) {
                                    onResolution("${bmp.width}x${bmp.height} MJPEG")
                                }
                                currentFrame = bmp
                                captureHandle.latestBitmapRef = bmp
                                streamState = StreamState.LIVE
                            }
                            capturingFrame = false
                        } else if (buffer.size() > 1_500_000) {
                            capturingFrame = false
                            buffer.reset()
                        }
                    }
                    prevByte = b
                }
                conn.disconnect()
            } catch (e: Exception) {
                streamState = StreamState.ERROR
                errorMessage = e.localizedMessage ?: "Sin señal MJPEG"
                onErrorNextCandidate()
            }
        }
    }

    Box(modifier = modifier) {
        currentFrame?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "MJPEG Live Frame",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        StreamOverlayState(
            streamState = streamState,
            streamUrl = streamUrl,
            errorMessage = errorMessage,
            onRetry = onManualRetry,
            onOpenAuth = onOpenAuth
        )
    }
}

@Composable
private fun V720HardwareStreamSurface(
    camera: CameraConfig,
    retryKey: Int,
    captureHandle: CameraFrameCaptureHandle,
    onResolution: (String) -> Unit,
    onManualRetry: () -> Unit,
    onOpenAuth: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var streamState by remember(camera.id, retryKey) { mutableStateOf(StreamState.CONNECTING) }
    var errorMessage by remember(camera.id, retryKey) { mutableStateOf("") }
    var currentFrame by remember(camera.id, retryKey) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(camera.id, camera.host, camera.deviceId, retryKey) {
        streamState = StreamState.CONNECTING
        errorMessage = ""
        V720StreamEngine.streamV720Camera(
            camera = camera,
            onFrame = { bmp ->
                if (currentFrame == null) {
                    onResolution("${bmp.width}x${bmp.height} V720")
                }
                currentFrame = bmp
                captureHandle.latestBitmapRef = bmp
                if (streamState != StreamState.LIVE) {
                    streamState = StreamState.LIVE
                }
            },
            onError = { err ->
                if (streamState != StreamState.LIVE) {
                    streamState = StreamState.ERROR
                    errorMessage = err
                }
            }
        )
    }

    Box(modifier = modifier) {
        currentFrame?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "V720 Live Frame",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        StreamOverlayState(
            streamState = streamState,
            streamUrl = "V720 (${camera.host.ifBlank { camera.deviceId }})",
            errorMessage = errorMessage,
            onRetry = onManualRetry,
            onOpenAuth = onOpenAuth
        )
    }
}

@Composable
private fun StreamOverlayState(
    streamState: StreamState,
    streamUrl: String,
    errorMessage: String,
    onRetry: () -> Unit,
    onOpenAuth: (() -> Unit)? = null
) {
    val sanitizedUrl = remember(streamUrl) {
        streamUrl.replace(Regex("://([^:]+):([^@]+)@"), "://$1:***@")
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (streamState) {
            StreamState.CONNECTING -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(
                        color = Color(0xFF38BDF8),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (errorMessage.isNotBlank()) errorMessage else "Conectando cámara...",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = sanitizedUrl,
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            StreamState.ERROR -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.VideocamOff,
                        contentDescription = null,
                        tint = Color(0xFFF87171),
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Sin conexión de video",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (errorMessage.isNotBlank()) {
                        Text(
                            text = errorMessage,
                            color = Color(0xFFFCA5A5),
                            fontSize = 10.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalButton(
                            onClick = onRetry,
                            modifier = Modifier.height(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reintentar", fontSize = 11.sp)
                        }
                        if (onOpenAuth != null) {
                            FilledTonalButton(
                                onClick = onOpenAuth,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFFF59E0B),
                                    contentColor = Color.Black
                                ),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Key,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clave", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            StreamState.LIVE -> {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(Color(0xFF22C55E), CircleShape)
                    )
                    Text(
                        text = "LIVE",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
