package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionException
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * Fits a photo or scan into what Claude accepts. The API rejects images over 10 MB (counted on the
 * base64 text) and scales anything beyond about 1568 px on the long side down itself, so a larger
 * image only costs upload size. Images that are already small pass through unchanged; others are
 * scaled to [MAX_EDGE] px on the long side and sent as JPEG. The stored original is never changed.
 */
object ClaudeImage {
    data class Prepared(
        val bytes: ByteArray,
        val mimeType: String,
    )

    const val MAX_EDGE = 2000
    private const val PASS_THROUGH_BYTES = 3_500_000
    private const val JPEG_QUALITY = 0.9f

    fun prepare(
        bytes: ByteArray,
        mimeType: String,
    ): Prepared {
        val image =
            ImageIO.read(ByteArrayInputStream(bytes))
                ?: throw ExtractionException("The image could not be read ($mimeType)")
        val longEdge = maxOf(image.width, image.height)
        if (bytes.size <= PASS_THROUGH_BYTES && longEdge <= MAX_EDGE) return Prepared(bytes, mimeType)

        val scale = minOf(1.0, MAX_EDGE.toDouble() / longEdge)
        val width = maxOf(1, (image.width * scale).toInt())
        val height = maxOf(1, (image.height * scale).toInt())
        val rgb = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = rgb.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.color = java.awt.Color.WHITE
            g.fillRect(0, 0, width, height)
            g.drawImage(image, 0, 0, width, height, null)
        } finally {
            g.dispose()
        }
        val out = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            ImageIO.createImageOutputStream(out).use { stream ->
                writer.output = stream
                val param =
                    writer.defaultWriteParam.apply {
                        compressionMode = ImageWriteParam.MODE_EXPLICIT
                        compressionQuality = JPEG_QUALITY
                    }
                writer.write(null, IIOImage(rgb, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        return Prepared(out.toByteArray(), "image/jpeg")
    }
}
