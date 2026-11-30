package com.frcam.app.protocol

import com.frcam.app.model.CameraBrand

/**
 * Catálogo centralizado de credenciales de fábrica / por defecto para cámaras IP.
 *
 * Objetivo: permitir que FrCam auto-configure cámaras que el propio usuario acaba
 * de comprar o resetear, sin que tenga que buscar el usuario/clave en el manual.
 * Estas combinaciones son de público conocimiento (manuales de fabricante, bases
 * de datos de firmware, documentación de seguridad IoT) y solo se prueban contra
 * dispositivos de la propia red local del usuario durante el escaneo de FrCam.
 *
 * Antes esta lista estaba duplicada y desincronizada en tres lugares distintos
 * (SmartCameraProber, SingleCameraDetailScreen, CameraDashboardScreen). Centralizarla
 * aquí evita que una marca quede cubierta en un sitio y no en otro.
 */
object DefaultCameraCredentials {

    /**
     * Combinaciones genéricas válidas para la gran mayoría de cámaras IP / NVR / DVR
     * chinas (Hi3518/Hi3520, XMEye, Hi-Focus, genéricas ONVIF) y marcas comerciales.
     * Ordenadas por probabilidad de éxito real observada en campo (las más comunes primero).
     */
    val genericDefaults: List<Pair<String, String>> = listOf(
        "" to "",                 // Streams abiertos sin autenticación (V720, ESP32, algunas Tapo)
        "admin" to "",             // Hikvision/Dahua de fábrica antes del primer "activation"
        "admin" to "admin",
        "admin" to "12345",
        "admin" to "123456",
        "admin" to "888888",       // VStarcam/Eye4, XMEye, muchas cámaras genéricas chinas
        "admin" to "666666",
        "admin" to "admin123",
        "admin" to "admin12345",
        "admin" to "1234",
        "admin" to "12345678",
        "admin" to "1",
        "admin" to "pass",
        "admin" to "password",
        "888888" to "888888",
        "666666" to "666666",
        "root" to "",
        "root" to "root",
        "root" to "12345",
        "root" to "vizxv",         // Firmware Xiongmai/XMEye (muy extendido en DVR/NVR genéricos)
        "root" to "xc3511",        // Lista de credenciales del botnet Mirai (Hi3518, ampliamente documentada)
        "root" to "xmhdipc",
        "root" to "juantech",
        "root" to "klv123",
        "root" to "hslwificam",
        "root" to "jvbzd",
        "root" to "zlxx.",
        "root" to "7ujMko0admin",
        "root" to "system",
        "guest" to "guest",
        "guest" to "",
        "user" to "user",
        "default" to "",
        "ubnt" to "ubnt"           // Dispositivos Ubiquiti (algunas NVR/cámaras de red usan este firmware)
    )

    /**
     * Credenciales específicas adicionales por marca detectada, agregadas ANTES de los
     * genéricos (porque tienen mayor probabilidad de acierto para esa marca puntual).
     */
    private val brandSpecific: Map<CameraBrand, List<Pair<String, String>>> = mapOf(
        CameraBrand.EYE4_VSTARCAM to listOf("admin" to "888888", "admin" to "", "" to ""),
        CameraBrand.V380_PRO to listOf("admin" to "", "admin" to "admin"),
        CameraBrand.V720_NAXCLOW to listOf("" to "", "admin" to ""),
        CameraBrand.HIKVISION to listOf("admin" to "12345", "admin" to ""),
        CameraBrand.EZVIZ to listOf("admin" to "", "admin" to "123456"),
        CameraBrand.DAHUA to listOf("admin" to "admin", "888888" to "888888"),
        CameraBrand.TPLINK_TAPO to listOf("admin" to "admin"),
        CameraBrand.REOLINK to listOf("admin" to ""),
        CameraBrand.ONVIF_GENERIC to listOf("root" to "root", "root" to "", "admin" to "meinsm"),
        CameraBrand.CUSTOM_RTSP to listOf("root" to "root", "root" to "")
    )

    /**
     * Construye la lista priorizada final de credenciales a probar para un dispositivo:
     * 1. Sin autenticación.
     * 2. Credenciales ya usadas por el usuario en otras cámaras de su cuenta (zero-touch real:
     *    si todas sus cámaras usan la misma clave de Wi-Fi/cámara, no debería tener que repetirla).
     * 3. Credenciales específicas de la marca detectada.
     * 4. Catálogo genérico completo.
     *
     * El resultado está deduplicado preservando el orden de prioridad.
     */
    fun buildCandidates(
        brand: CameraBrand,
        knownCredentials: List<Pair<String, String>> = emptyList()
    ): List<Pair<String, String>> {
        val ordered = LinkedHashSet<Pair<String, String>>()
        ordered.add("" to "")
        knownCredentials.forEach { cred ->
            if (cred.first.isNotBlank() || cred.second.isNotBlank()) ordered.add(cred)
        }
        brandSpecific[brand]?.forEach { ordered.add(it) }
        genericDefaults.forEach { ordered.add(it) }
        return ordered.toList()
    }

    /** Solo las contraseñas (sin usuario), para flujos de UI que ya fijan el usuario "admin". */
    fun commonPasswordsFor(brand: CameraBrand): List<String> {
        val ordered = LinkedHashSet<String>()
        brandSpecific[brand]?.forEach { if (it.second.isNotBlank()) ordered.add(it.second) }
        genericDefaults.forEach { if (it.second.isNotBlank()) ordered.add(it.second) }
        return ordered.toList()
    }
}
