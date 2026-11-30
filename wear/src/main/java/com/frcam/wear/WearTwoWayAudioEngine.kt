package com.frcam.wear

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.frcam.app.model.CameraBrand
import com.frcam.app.model.CameraConfig
import com.frcam.app.protocol.V380NativeProtocol
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.min

object WearG711Utils {

    // ITU-T G.711 A-law decompression table (8-bit A-law -> 16-bit linear PCM)
    private val aLawToPcmTable = ShortArray(256) { i ->
        var a = i xor 0x55
        var t = (a and 0x0F) shl 4
        val seg = (a and 0x70) shr 4
        when (seg) {
            0 -> t += 8
            1 -> t += 0x108
            else -> t = (t + 0x108) shl (seg - 1)
        }
        (if ((a and 0x80) != 0) t else -t).toShort()
    }

    fun decodeAlawToPcm(alawBytes: ByteArray, offset: Int = 0, length: Int = alawBytes.size - offset): ShortArray {
        val count = min(length, alawBytes.size - offset).coerceAtLeast(0)
        val pcm = ShortArray(count)
        for (i in 0 until count) {
            val unsigned = alawBytes[offset + i].toInt() and 0xFF
            pcm[i] = aLawToPcmTable[unsigned]
        }
        return pcm
    }

    fun encodePcmToAlaw(pcmSamples: ShortArray, count: Int = pcmSamples.size): ByteArray {
        val alaw = ByteArray(count)
        for (i in 0 until count) {
            var sample = pcmSamples[i].toInt()
            val sign = if (sample >= 0) 0x80 else 0x00
            if (sample < 0) sample = -sample
            if (sample > 32767) sample = 32767

            val compressed: Int = when {
                sample >= 16384 -> 0x70 or ((sample shr 10) and 0x0F)
                sample >= 8192 -> 0x60 or ((sample shr 9) and 0x0F)
                sample >= 4096 -> 0x50 or ((sample shr 8) and 0x0F)
                sample >= 2048 -> 0x40 or ((sample shr 7) and 0x0F)
                sample >= 1024 -> 0x30 or ((sample shr 6) and 0x0F)
                sample >= 512 -> 0x20 or ((sample shr 5) and 0x0F)
                sample >= 256 -> 0x10 or ((sample shr 4) and 0x0F)
                else -> sample shr 4
            }
            alaw[i] = ((compressed or sign) xor 0x55).toByte()
        }
        return alaw
    }

    fun encodePcmToUlaw(pcmSamples: ShortArray, count: Int = pcmSamples.size): ByteArray {
        val bias = 0x84
        val clip = 32635
        val out = ByteArray(count)
        for (i in 0 until count) {
            var s = pcmSamples[i].toInt()
            val sign = (s shr 8) and 0x80
            if (sign != 0) s = -s
            if (s > clip) s = clip
            s += bias
            var exponent = 7
            var mask = 0x4000
            while (exponent > 0 && (s and mask) == 0) {
                exponent--
                mask = mask shr 1
            }
            val mantissa = (s shr (exponent + 3)) and 0x0F
            out[i] = (sign or (exponent shl 4) or mantissa).inv().toByte()
        }
        return out
    }
}

internal object WearHttpDigest {
    private fun md5(s: String): String =
        java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun param(challenge: String, name: String): String? =
        Regex("""$name="?([^",]*)"?""", RegexOption.IGNORE_CASE).find(challenge)?.groupValues?.get(1)

    fun header(method: String, uri: String, user: String, pass: String, challenge: String): String? {
        if (challenge.startsWith("Basic", ignoreCase = true)) {
            val b64 = android.util.Base64.encodeToString("$user:$pass".toByteArray(), android.util.Base64.NO_WRAP)
            return "Basic $b64"
        }
        if (!challenge.startsWith("Digest", ignoreCase = true)) return null
        val realm = param(challenge, "realm") ?: return null
        val nonce = param(challenge, "nonce") ?: return null
        val opaque = param(challenge, "opaque")
        val qop = param(challenge, "qop")?.split(",")?.map { it.trim() }?.firstOrNull { it == "auth" }
        val ha1 = md5("$user:$realm:$pass")
        val ha2 = md5("$method:$uri")
        val cnonce = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
        val nc = "00000001"
        val response = if (qop != null) md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2") else md5("$ha1:$nonce:$ha2")
        return buildString {
            append("Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$response\"")
            if (qop != null) append(", qop=$qop, nc=$nc, cnonce=\"$cnonce\"")
            if (opaque != null) append(", opaque=\"$opaque\"")
        }
    }

    fun probeChallenge(baseUrl: String, path: String): String? {
        return try {
            val conn = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 3000
                requestMethod = "GET"
            }
            val code = conn.responseCode
            val challenge = conn.getHeaderField("WWW-Authenticate")
            conn.disconnect()
            if (code == 401) challenge else ""
        } catch (_: Exception) {
            null
        }
    }
}

class WearHttpTalkSession private constructor(
    private val conn: HttpURLConnection,
    private val stream: OutputStream,
    private val onClose: (() -> Unit)?
) {
    fun write(bytes: ByteArray): Boolean = try {
        stream.write(bytes)
        stream.flush()
        true
    } catch (_: Exception) {
        false
    }

    fun close() {
        try { stream.close() } catch (_: Exception) {}
        try { conn.disconnect() } catch (_: Exception) {}
        try { onClose?.invoke() } catch (_: Exception) {}
    }

    companion object {
        fun open(camera: CameraConfig): Pair<WearHttpTalkSession, Boolean>? {
            val host = camera.host.trim()
            if (host.isBlank()) return null
            val base = "http://$host:${camera.httpPort}"
            val isHik = camera.brand == CameraBrand.HIKVISION
            val path = if (isHik) "/ISAPI/System/TwoWayAudio/channels/1/audioData"
            else "/cgi-bin/audio.cgi?action=postAudio&httptype=singlepart&channel=1"
            val method = if (isHik) "PUT" else "POST"
            val challenge = WearHttpDigest.probeChallenge(base, if (isHik) "/ISAPI/System/deviceInfo" else "/cgi-bin/magicBox.cgi?action=getSystemInfo")
                ?: return null

            fun auth(m: String, p: String) = if (challenge.isBlank()) null
            else WearHttpDigest.header(m, p, camera.username, camera.password, challenge)

            if (isHik) {
                try {
                    val openPath = "/ISAPI/System/TwoWayAudio/channels/1/open"
                    val c = (URL(base + openPath).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3000
                        readTimeout = 3000
                        requestMethod = "PUT"
                        auth("PUT", openPath)?.let { setRequestProperty("Authorization", it) }
                        doOutput = true
                        setFixedLengthStreamingMode(0)
                    }
                    c.outputStream.close()
                    val code = c.responseCode
                    c.disconnect()
                    if (code !in 200..299) return null
                } catch (_: Exception) {
                    return null
                }
            }

            return try {
                val conn = (URL(base + path).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 0
                    requestMethod = method
                    doOutput = true
                    setFixedLengthStreamingMode(999_999_999L)
                    setRequestProperty("Content-Type", if (isHik) "application/octet-stream" else "Audio/G.711A")
                    auth(method, path)?.let { setRequestProperty("Authorization", it) }
                }
                val closer: (() -> Unit)? = if (isHik) {
                    {
                        try {
                            val closePath = "/ISAPI/System/TwoWayAudio/channels/1/close"
                            val c = (URL(base + closePath).openConnection() as HttpURLConnection).apply {
                                connectTimeout = 2000
                                readTimeout = 2000
                                requestMethod = "PUT"
                                auth("PUT", closePath)?.let { setRequestProperty("Authorization", it) }
                                doOutput = true
                                setFixedLengthStreamingMode(0)
                            }
                            c.outputStream.close()
                            c.responseCode
                            c.disconnect()
                        } catch (_: Exception) {}
                    }
                } else null
                WearHttpTalkSession(conn, conn.outputStream, closer) to isHik
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * Decodificador IMA-ADPCM (4-bit) para cámaras V380 legacy (0x16, 8 kHz mono).
 */
class WearImaAdpcmDecoder {
    private var predictor: Int = 0
    private var stepIndex: Int = 0

    fun reset() {
        predictor = 0
        stepIndex = 0
    }

    private fun decodeNibble(code: Int): Short {
        val step = STEP_TABLE[stepIndex]
        var diff = step shr 3
        if ((code and 4) != 0) diff += step
        if ((code and 2) != 0) diff += step shr 1
        if ((code and 1) != 0) diff += step shr 2
        predictor = if ((code and 8) != 0) predictor - diff else predictor + diff
        if (predictor > 32767) predictor = 32767
        else if (predictor < -32768) predictor = -32768
        stepIndex = (stepIndex + INDEX_TABLE[code and 0x0F]).coerceIn(0, 88)
        return predictor.toShort()
    }

    fun decode(data: ByteArray, offset: Int, length: Int): ShortArray {
        val count = min(length, data.size - offset).coerceAtLeast(0)
        val out = ShortArray(count * 2)
        var outIdx = 0
        for (i in 0 until count) {
            val b = data[offset + i].toInt() and 0xFF
            out[outIdx++] = decodeNibble(b and 0x0F)
            out[outIdx++] = decodeNibble((b ushr 4) and 0x0F)
        }
        return out
    }

    companion object {
        private val INDEX_TABLE = intArrayOf(
            -1, -1, -1, -1, 2, 4, 6, 8,
            -1, -1, -1, -1, 2, 4, 6, 8
        )
        private val STEP_TABLE = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31,
            34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
            157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544,
            598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878,
            2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894,
            6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818,
            18500, 20350, 22385, 24623, 27086, 29794, 32767
        )
    }
}

/**
 * Reproductor de audio del micrófono de la cámara en el parlante del reloj Wear OS
 * (V380 Pro 0x1A G.711 A-law PCMA descifrado, V380 legacy 0x16 IMA-ADPCM, y Ring L16 PCM).
 */
class WearCameraAudioPlayer(private val sampleRate: Int = 8000) {

    private var audioTrack: AudioTrack? = null
    private var isPlaying = false
    @Volatile
    private var isMuted = true
    private val imaDecoder = WearImaAdpcmDecoder()

    init {
        try {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(sampleRate * 4)

            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {}
    }

    fun resetDecoderState() {
        imaDecoder.reset()
    }

    fun setMuted(muted: Boolean) {
        isMuted = muted
        try {
            if (muted) {
                if (isPlaying) {
                    audioTrack?.pause()
                    audioTrack?.flush()
                    isPlaying = false
                }
            } else {
                if (!isPlaying && audioTrack?.state == AudioTrack.STATE_INITIALIZED) {
                    audioTrack?.play()
                    isPlaying = true
                }
            }
        } catch (_: Exception) {}
    }

    fun playV380AudioFrame(audioBytes: ByteArray, packetType: Byte) {
        if (isMuted || audioTrack == null || audioBytes.isEmpty()) return
        try {
            if (!isPlaying && audioTrack?.state == AudioTrack.STATE_INITIALIZED) {
                audioTrack?.play()
                isPlaying = true
            }

            val pcm: ShortArray = when (packetType) {
                0x1A.toByte() -> WearG711Utils.decodeAlawToPcm(audioBytes, 0, audioBytes.size)
                0x16.toByte() -> imaDecoder.decode(audioBytes, 0, audioBytes.size)
                else -> WearG711Utils.decodeAlawToPcm(audioBytes, 0, audioBytes.size)
            }

            if (pcm.isNotEmpty()) {
                audioTrack?.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
            }
        } catch (_: Exception) {}
    }

    fun playAudioFrame(audioBytes: ByteArray, isAlaw: Boolean = true) {
        if (isMuted || audioTrack == null || audioBytes.isEmpty()) return
        try {
            if (!isPlaying && audioTrack?.state == AudioTrack.STATE_INITIALIZED) {
                audioTrack?.play()
                isPlaying = true
            }

            val pcm: ShortArray = if (isAlaw) {
                WearG711Utils.decodeAlawToPcm(audioBytes, 0, audioBytes.size)
            } else {
                val samples = ShortArray(audioBytes.size / 2)
                for (i in samples.indices) {
                    samples[i] = ((audioBytes[i * 2].toInt() and 0xFF) or (audioBytes[i * 2 + 1].toInt() shl 8)).toShort()
                }
                samples
            }

            if (pcm.isNotEmpty()) {
                audioTrack?.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
            }
        } catch (_: Exception) {}
    }

    fun release() {
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {}
        audioTrack = null
        isPlaying = false
    }
}

/**
 * Transmisor de voz desde el micrófono del reloj hacia el parlante de la cámara IP (Intercomunicador).
 */
class WearIntercomBroadcaster(private val context: Context) {

    private var recordJob: Job? = null
    private var audioRecord: AudioRecord? = null

    private val _isBroadcasting = MutableStateFlow(false)
    val isBroadcasting: StateFlow<Boolean> = _isBroadcasting.asStateFlow()

    fun startBroadcasting(
        camera: CameraConfig,
        scope: CoroutineScope,
        onError: (String) -> Unit
    ) {
        if (_isBroadcasting.value) return

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError("Se requiere permiso de Micrófono en el reloj para hablar por la cámara.")
            return
        }

        val supportsTalk = camera.isV380NativeProtocol() ||
            camera.brand == CameraBrand.EYE4_VSTARCAM ||
            camera.brand == CameraBrand.HIKVISION ||
            camera.brand == CameraBrand.DAHUA ||
            camera.brand == CameraBrand.RING_CLOUD

        if (!supportsTalk) {
            onError("La cámara ${camera.brand.displayName} no admite retorno de audio en el reloj.")
            return
        }

        val sampleRate = 8000
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT
        val bufferSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat).coerceAtLeast(1024)

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                channelConfig,
                audioFormat,
                bufferSize
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                onError("No se pudo iniciar el micrófono del reloj.")
                return
            }

            audioRecord?.startRecording()
            _isBroadcasting.value = true

            recordJob = scope.launch(Dispatchers.IO) {
                val pcmBuffer = ShortArray(320)
                var seq = 0
                var talk: Pair<WearHttpTalkSession, Boolean>? = null

                val doorbotId = if (camera.brand == CameraBrand.RING_CLOUD) {
                    camera.deviceId.filter { it.isDigit() }.toLongOrNull() ?: 0L
                } else 0L

                val phoneHost = (WearCameraStorage.lastKnownPhoneIp ?: camera.remoteHost.ifBlank { camera.host })
                    .trim().removePrefix("http://").substringBefore(":")

                val connectedNodes = if (camera.brand == CameraBrand.RING_CLOUD) {
                    try {
                        Wearable.getNodeClient(context).connectedNodes.await()
                    } catch (_: Exception) {
                        emptyList()
                    }
                } else emptyList()

                if (camera.brand == CameraBrand.HIKVISION || camera.brand == CameraBrand.DAHUA) {
                    talk = WearHttpTalkSession.open(camera)
                    if (talk == null) {
                        withContext(Dispatchers.Main) {
                            onError("No se pudo conectar al parlante de la cámara.")
                            stopBroadcasting()
                        }
                        return@launch
                    }
                }

                try {
                    while (isActive && _isBroadcasting.value) {
                        val readSamples = audioRecord?.read(pcmBuffer, 0, pcmBuffer.size) ?: -1
                        if (readSamples > 0) {
                            when {
                                camera.isV380NativeProtocol() -> {
                                    val alaw = WearG711Utils.encodePcmToAlaw(pcmBuffer, readSamples)
                                    V380NativeProtocol.sendAudioTalkChunk(camera.id, alaw, seq++)
                                }
                                camera.brand == CameraBrand.EYE4_VSTARCAM -> {
                                    sendEye4AudioTalkChunk(camera, WearG711Utils.encodePcmToAlaw(pcmBuffer, readSamples))
                                }
                                camera.brand == CameraBrand.RING_CLOUD -> {
                                    val pcmBytes = ByteArray(readSamples * 2)
                                    for (i in 0 until readSamples) {
                                        val s = pcmBuffer[i].toInt()
                                        pcmBytes[i * 2] = (s and 0xFF).toByte()
                                        pcmBytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                                    }
                                    if (connectedNodes.isNotEmpty()) {
                                        connectedNodes.forEach { node ->
                                            Wearable.getMessageClient(context).sendMessage(node.id, "/frcam/ring_mic", pcmBytes)
                                        }
                                    }
                                    if (phoneHost.isNotBlank() && !phoneHost.endsWith(".")) {
                                        try {
                                            val url = URL("http://$phoneHost:49880/ring_mic?id=$doorbotId")
                                            val conn = (url.openConnection() as HttpURLConnection).apply {
                                                connectTimeout = 800
                                                readTimeout = 800
                                                requestMethod = "POST"
                                                doOutput = true
                                                setFixedLengthStreamingMode(pcmBytes.size)
                                                outputStream.use { it.write(pcmBytes) }
                                            }
                                            conn.responseCode
                                            conn.disconnect()
                                        } catch (_: Exception) {}
                                    }
                                }
                                talk != null -> {
                                    val (session, isUlaw) = talk
                                    val bytes = if (isUlaw) WearG711Utils.encodePcmToUlaw(pcmBuffer, readSamples)
                                    else WearG711Utils.encodePcmToAlaw(pcmBuffer, readSamples)
                                    session.write(bytes)
                                }
                            }
                        }
                    }
                } finally {
                    talk?.first?.close()
                }
            }
        } catch (e: Exception) {
            _isBroadcasting.value = false
            onError("Error de micrófono: ${e.message}")
        }
    }

    fun stopBroadcasting() {
        _isBroadcasting.value = false
        recordJob?.cancel()
        recordJob = null
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null
    }

    private fun sendEye4AudioTalkChunk(camera: CameraConfig, alawBytes: ByteArray) {
        if (camera.host.isBlank()) return
        try {
            val url = "http://${camera.host}:${camera.httpPort}/audiostream.cgi"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 1000
                readTimeout = 1000
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "audio/basic")
                val creds = "${camera.username}:${camera.password}"
                val b64 = android.util.Base64.encodeToString(creds.toByteArray(), android.util.Base64.NO_WRAP)
                setRequestProperty("Authorization", "Basic $b64")
            }
            conn.outputStream.use { it.write(alawBytes) }
            conn.responseCode
            conn.disconnect()
        } catch (_: Exception) {}
    }
}
