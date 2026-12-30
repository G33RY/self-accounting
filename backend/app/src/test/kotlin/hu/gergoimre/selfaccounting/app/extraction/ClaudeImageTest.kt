package hu.gergoimre.selfaccounting.app.extraction

import hu.gergoimre.selfaccounting.app.extraction.internal.ClaudeImage
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Random
import javax.imageio.ImageIO

class ClaudeImageTest {
    /** Random pixels do not compress, like a high-resolution scan saved as PNG. */
    private fun noisyPng(
        width: Int,
        height: Int,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val random = Random(1)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, random.nextInt(0xFFFFFF))
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    @Test
    fun `a scan too big for Claude is scaled down to a JPEG under the 10 MB base64 limit`() {
        val scan = noisyPng(2900, 4100)
        (Base64.getEncoder().encodeToString(scan).length > 10_485_760) shouldBe true

        val prepared = ClaudeImage.prepare(scan, "image/png")

        prepared.mimeType shouldBe "image/jpeg"
        Base64.getEncoder().encodeToString(prepared.bytes).length shouldBeLessThan 10_485_760
        val result = ImageIO.read(ByteArrayInputStream(prepared.bytes))
        maxOf(result.width, result.height) shouldBeLessThanOrEqual ClaudeImage.MAX_EDGE
        (result.width.toDouble() / result.height) shouldBe (2900.0 / 4100 plusOrMinus 0.01)
    }

    @Test
    fun `a small photo is sent unchanged`() {
        val photo = noisyPng(800, 600)

        val prepared = ClaudeImage.prepare(photo, "image/png")

        prepared.mimeType shouldBe "image/png"
        prepared.bytes.contentEquals(photo) shouldBe true
    }
}
