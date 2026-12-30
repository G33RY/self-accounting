package hu.gergoimre.selfaccounting.app.intake

import hu.gergoimre.selfaccounting.app.document.api.FileTypes
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class FileTypesTest {
    @Test
    fun `the content decides, not the label`() {
        FileTypes.detect(TestMails.PDF, "invoice.bin", "application/octet-stream") shouldBe FileTypes.PDF
        FileTypes.detect("<?xml version=\"1.0\"?><a/>".toByteArray(), null, "application/octet-stream") shouldBe FileTypes.XML
        FileTypes.detect(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "<?xml ?>".toByteArray(), null, null) shouldBe
            FileTypes.XML
    }

    @Test
    fun `a file claiming to be a PDF without the PDF header is refused`() {
        FileTypes.detect("hello".toByteArray(), "fake.pdf", "application/pdf") shouldBe null
        FileTypes.detect("hello".toByteArray(), "notes.txt", "text/plain") shouldBe null
    }

    @Test
    fun `only PDFs and the image types Claude reads are extractable`() {
        FileTypes.isExtractable(FileTypes.PDF) shouldBe true
        FileTypes.isExtractable("image/png") shouldBe true
        FileTypes.isExtractable("image/heic") shouldBe false
        FileTypes.isExtractable(FileTypes.XML) shouldBe false
    }
}
