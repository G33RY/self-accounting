package hu.gergoimre.selfaccounting.app.document.storage

import hu.gergoimre.selfaccounting.app.document.api.DocumentStorage
import hu.gergoimre.selfaccounting.app.document.api.StorageException
import hu.gergoimre.selfaccounting.app.document.internal.storage.R2DocumentStorage
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import software.amazon.awssdk.core.ResponseBytes
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectResponse
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectResponse
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.time.LocalDate

/** The `documents/` prefix of the shared bucket is locked for 8 years: the app writes only there and never overwrites a key. */
class R2DocumentStorageTest {
    private val s3 = mock(S3Client::class.java)
    private val storage = R2DocumentStorage(s3, "accounting")
    private val bytes = "invoice".toByteArray()
    private val sha = sha256Hex(bytes)
    private val key = DocumentStorage.key(null, LocalDate.of(2026, 12, 1), sha)

    private fun preconditionFailed(): S3Exception =
        S3Exception
            .builder()
            .statusCode(412)
            .message("PreconditionFailed")
            .build() as S3Exception

    @Test
    fun `every put is conditional on the key not existing and carries the sha256`() {
        storage.put(key, bytes, "application/pdf")

        val request = ArgumentCaptor.forClass(PutObjectRequest::class.java)
        verify(s3).putObject(request.capture(), any(RequestBody::class.java))
        request.value.ifNoneMatch() shouldBe "*"
        request.value.metadata()["sha256"] shouldBe sha
    }

    @Test
    fun `every object lives under the locked documents prefix, never beside the Worker's intake prefix`() {
        storage.put(key, bytes, "application/pdf")
        storage.put(DocumentStorage.key("nav-xml", LocalDate.of(2026, 12, 1), sha), bytes, "application/xml")
        doReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), bytes))
            .`when`(s3)
            .getObjectAsBytes(any(GetObjectRequest::class.java))
        storage.get(key)

        val puts = ArgumentCaptor.forClass(PutObjectRequest::class.java)
        verify(s3, times(2)).putObject(puts.capture(), any(RequestBody::class.java))
        puts.allValues.map { it.key() } shouldBe listOf("documents/2026/12/$sha", "documents/nav-xml/2026/12/$sha")
        puts.allValues.map { it.bucket() } shouldBe listOf("accounting", "accounting")
        val get = ArgumentCaptor.forClass(GetObjectRequest::class.java)
        verify(s3).getObjectAsBytes(get.capture())
        get.value.key() shouldBe "documents/2026/12/$sha"
    }

    @Test
    fun `the existing object is checked under the same prefix`() {
        doThrow(preconditionFailed()).`when`(s3).putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java))
        doReturn(
            HeadObjectResponse.builder().metadata(mapOf("sha256" to sha)).build(),
        ).`when`(s3).headObject(any(HeadObjectRequest::class.java))

        storage.put(key, bytes, "application/pdf")

        val head = ArgumentCaptor.forClass(HeadObjectRequest::class.java)
        verify(s3).headObject(head.capture())
        head.value.key() shouldBe "documents/2026/12/$sha"
    }

    @Test
    fun `an existing key with the same sha256 counts as already stored`() {
        doThrow(preconditionFailed()).`when`(s3).putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java))
        doReturn(
            HeadObjectResponse.builder().metadata(mapOf("sha256" to sha)).build(),
        ).`when`(s3).headObject(any(HeadObjectRequest::class.java))

        storage.put(key, bytes, "application/pdf")
    }

    @Test
    fun `an existing key with other content is an error, never an overwrite`() {
        doThrow(preconditionFailed()).`when`(s3).putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java))
        doReturn(
            HeadObjectResponse.builder().metadata(mapOf("sha256" to "0".repeat(64))).build(),
        ).`when`(s3).headObject(any(HeadObjectRequest::class.java))

        shouldThrow<StorageException> { storage.put(key, bytes, "application/pdf") }
    }

    @Test
    fun `a key that is not the content's sha256 is refused before any write`() {
        shouldThrow<IllegalArgumentException> { storage.put("2026/12/report.pdf", bytes, "application/pdf") }
    }
}
