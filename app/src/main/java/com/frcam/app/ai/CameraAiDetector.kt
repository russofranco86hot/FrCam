package com.frcam.app.ai

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

enum class AiCategory(val title: String, val emoji: String) {
    PERSON("Persona", "🚶"),
    PET("Mascota", "🐕"),
    VEHICLE("Vehículo", "🚗"),
    NATURE("Vegetación / Viento", "🍃"),
    OBJECT("Objeto", "📦"),
    GENERAL("Movimiento", "🚨")
}

data class AiDetection(
    val category: AiCategory,
    val label: String,
    val confidence: Float,
    val emoji: String,
    val isSmartTarget: Boolean
) {
    val displayBadge: String
        get() = if (confidence > 0f) "$emoji $label ${"%.0f".format(confidence * 100)}%" else "$emoji $label"
}

/**
 * Motor de detección inteligente por IA (Google ML Kit on-device).
 * Analiza cuadros de video en tiempo real sin enviar datos a la nube para clasificar:
 * - Personas (hombre, mujer, niño, peatón)
 * - Mascotas (perros, gatos, pájaros, animales)
 * - Vehículos (autos, motos, bicicletas, camiones)
 * - Vegetación (hojas, plantas, ramas movidas por viento)
 */
object CameraAiDetector {

    private val labeler by lazy {
        val options = ImageLabelerOptions.Builder()
            .setConfidenceThreshold(0.60f)
            .build()
        ImageLabeling.getClient(options)
    }

    private val PERSON_LABELS = setOf(
        "person", "human", "man", "woman", "girl", "boy", "child", "pedestrian", "face"
    )
    private val DOG_LABELS = setOf("dog", "puppy")
    private val CAT_LABELS = setOf("cat", "kitten")
    private val VEHICLE_LABELS = setOf(
        "car", "vehicle", "automobile", "motorcycle", "bicycle", "truck", "van", "bus"
    )
    private val NATURE_LABELS = setOf(
        "plant", "tree", "leaf", "flora", "flower", "grass", "branch", "vegetation", "lawn"
    )

    /**
     * Clasifica el objeto en movimiento. Si se provee [motionRegion], recorta la zona con
     * actividad real (con margen del 25%) para evitar falsos positivos sobre objetos estáticos
     * del fondo (alfombras, muebles, arbustos, sombras).
     */
    suspend fun analyzeFrame(bitmap: Bitmap, motionRegion: Rect? = null): AiDetection {
        if (bitmap.isRecycled || bitmap.width < 32 || bitmap.height < 32) {
            return AiDetection(AiCategory.GENERAL, "Movimiento", 0f, "🚨", false)
        }

        var cropped: Bitmap? = null
        return try {
            val targetBitmap = if (motionRegion != null && motionRegion.width() > 0 && motionRegion.height() > 0) {
                val padX = (motionRegion.width() * 0.25f).toInt().coerceAtLeast(24)
                val padY = (motionRegion.height() * 0.25f).toInt().coerceAtLeast(24)
                var left = (motionRegion.left - padX).coerceAtLeast(0)
                var top = (motionRegion.top - padY).coerceAtLeast(0)
                var right = (motionRegion.right + padX).coerceAtMost(bitmap.width)
                var bottom = (motionRegion.bottom + padY).coerceAtMost(bitmap.height)

                // Garantizar tamaño mínimo razonable para el clasificador
                val minSide = 140
                if (right - left < minSide && bitmap.width >= minSide) {
                    val cx = (left + right) / 2
                    left = (cx - minSide / 2).coerceIn(0, bitmap.width - minSide)
                    right = left + minSide
                }
                if (bottom - top < minSide && bitmap.height >= minSide) {
                    val cy = (top + bottom) / 2
                    top = (cy - minSide / 2).coerceIn(0, bitmap.height - minSide)
                    bottom = top + minSide
                }

                val w = (right - left).coerceAtLeast(1)
                val h = (bottom - top).coerceAtLeast(1)
                if (w < bitmap.width || h < bitmap.height) {
                    cropped = Bitmap.createBitmap(bitmap, left, top, w, h)
                    cropped!!
                } else {
                    bitmap
                }
            } else {
                bitmap
            }

            val image = InputImage.fromBitmap(targetBitmap, 0)
            val rawLabels = suspendCancellableCoroutine { cont ->
                labeler.process(image)
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resume(emptyList()) }
            }

            if (rawLabels.isEmpty()) {
                return AiDetection(AiCategory.GENERAL, "Movimiento", 0f, "🚨", false)
            }

            // Ordenar por confianza descendente y evaluar solo las etiquetas principales
            val topLabels = rawLabels.sortedByDescending { it.confidence }.take(4)

            // 1. Detectar Personas (máxima prioridad, umbral >= 65%)
            for (lbl in topLabels) {
                val t = lbl.text.lowercase()
                if (t in PERSON_LABELS && lbl.confidence >= 0.65f) {
                    return AiDetection(
                        category = AiCategory.PERSON,
                        label = "Persona",
                        confidence = lbl.confidence,
                        emoji = "🚶",
                        isSmartTarget = true
                    )
                }
            }

            // 2. Detectar Vehículos (umbral >= 68%)
            for (lbl in topLabels) {
                val t = lbl.text.lowercase()
                if (t in VEHICLE_LABELS && lbl.confidence >= 0.68f) {
                    val name = when {
                        "motorcycle" in t -> "Moto"
                        "bicycle" in t -> "Bicicleta"
                        "truck" in t -> "Camión"
                        else -> "Vehículo"
                    }
                    return AiDetection(
                        category = AiCategory.VEHICLE,
                        label = name,
                        confidence = lbl.confidence,
                        emoji = when (name) {
                            "Moto" -> "🏍️"
                            "Bicicleta" -> "🚲"
                            else -> "🚗"
                        },
                        isSmartTarget = true
                    )
                }
            }

            // 3. Detectar Mascotas: exigir etiqueta específica (perro/gato), alta certeza (>= 78%)
            // y que esté entre las 2 etiquetas principales para eliminar falsos positivos sobre el fondo.
            for ((idx, lbl) in topLabels.take(2).withIndex()) {
                if (idx > 1) break
                val t = lbl.text.lowercase()
                if (t in DOG_LABELS && lbl.confidence >= 0.78f) {
                    return AiDetection(
                        category = AiCategory.PET,
                        label = "Perro",
                        confidence = lbl.confidence,
                        emoji = "🐕",
                        isSmartTarget = true
                    )
                }
                if (t in CAT_LABELS && lbl.confidence >= 0.78f) {
                    return AiDetection(
                        category = AiCategory.PET,
                        label = "Gato",
                        confidence = lbl.confidence,
                        emoji = "🐈",
                        isSmartTarget = true
                    )
                }
            }

            // 4. Detectar si es solo vegetación / hojas / viento
            val best = topLabels.first()
            val bestText = best.text.lowercase()
            if (bestText in NATURE_LABELS && best.confidence >= 0.62f) {
                return AiDetection(
                    category = AiCategory.NATURE,
                    label = "Vegetación / Viento",
                    confidence = best.confidence,
                    emoji = "🍃",
                    isSmartTarget = false
                )
            }

            // 5. Sin clasificación de alta certeza: reportar movimiento general sin inventar etiquetas
            AiDetection(AiCategory.GENERAL, "Movimiento", 0f, "🚨", false)
        } catch (_: Exception) {
            AiDetection(AiCategory.GENERAL, "Movimiento", 0f, "🚨", false)
        } finally {
            try {
                if (cropped != null && !cropped!!.isRecycled) cropped!!.recycle()
            } catch (_: Exception) {}
        }
    }
}
