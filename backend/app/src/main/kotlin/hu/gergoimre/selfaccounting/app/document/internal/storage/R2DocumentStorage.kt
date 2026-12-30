package hu.gergoimre.selfaccounting.app.document.internal.storage

import hu.gergoimre.selfaccounting.app.document.api.DocumentStorage
import hu.gergoimre.selfaccounting.app.document.api.StorageException
import hu.gergoimre.selfaccounting.app.document.api.StoredObjectMissingException
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception

/**
 * Cloudflare R2 through its S3-compatible API. The bucket is shared with the e-mail Worker (which
 * writes under `intake/`); every object of the app lives under [PREFIX], the only prefix with the
 * 8-year bucket lock. The prefix is fixed here, not configured, so no setting can put a document
 * outside the lock. A locked object can never be overwritten: every put is conditional
 * (`If-None-Match: *`), and a key that already exists is accepted only when it holds the same bytes.
 * The keys the rest of the app sees (and stores) are relative to [PREFIX].
 */
class R2DocumentStorage(
    private val s3: S3Client,
    private val bucket: String,
) : DocumentStorage {
    override fun put(
        key: String,
        bytes: ByteArray,
        contentType: String,
    ) {
        val sha = DocumentStorage.requireContentAddressed(key, bytes)
        try {
            s3.putObject(
                PutObjectRequest
                    .builder()
                    .bucket(bucket)
                    .key(objectKey(key))
                    .contentType(contentType)
                    .ifNoneMatch("*")
                    .metadata(mapOf(SHA256_METADATA to sha))
                    .build(),
                RequestBody.fromBytes(bytes),
            )
        } catch (e: S3Exception) {
            // 412: the key exists (R2 may answer 409 for a concurrent conditional write).
            if (e.statusCode() != PRECONDITION_FAILED &&
                e.statusCode() != CONFLICT
            ) {
                throw StorageException("Storing $key in R2 failed: ${e.message}", e)
            }
            verifyExisting(key, sha)
        } catch (e: SdkException) {
            throw StorageException("Storing $key in R2 failed: ${e.message}", e)
        }
    }

    override fun get(key: String): ByteArray =
        try {
            s3
                .getObjectAsBytes(
                    GetObjectRequest
                        .builder()
                        .bucket(bucket)
                        .key(objectKey(key))
                        .build(),
                ).asByteArray()
        } catch (e: S3Exception) {
            if (e.statusCode() == NOT_FOUND) throw StoredObjectMissingException(key, e)
            throw StorageException("Reading $key from R2 failed: ${e.message}", e)
        } catch (e: SdkException) {
            throw StorageException("Reading $key from R2 failed: ${e.message}", e)
        }

    override fun exists(key: String): Boolean =
        try {
            s3.headObject(
                HeadObjectRequest
                    .builder()
                    .bucket(bucket)
                    .key(objectKey(key))
                    .build(),
            )
            true
        } catch (e: S3Exception) {
            if (e.statusCode() != NOT_FOUND) throw StorageException("Checking $key in R2 failed: ${e.message}", e)
            false
        } catch (e: SdkException) {
            throw StorageException("Checking $key in R2 failed: ${e.message}", e)
        }

    /** An object stored before the sha256 metadata existed is downloaded and hashed instead. */
    private fun verifyExisting(
        key: String,
        sha: String,
    ) {
        val stored =
            try {
                s3
                    .headObject(
                        HeadObjectRequest
                            .builder()
                            .bucket(bucket)
                            .key(objectKey(key))
                            .build(),
                    ).metadata()[SHA256_METADATA]
                    ?: sha256Hex(get(key))
            } catch (e: SdkException) {
                throw StorageException("Checking the existing $key in R2 failed: ${e.message}", e)
            }
        if (!stored.equals(sha, ignoreCase = true)) {
            throw StorageException(
                "$key already exists in R2 with different content (sha256 $stored, new $sha); locked objects are never overwritten",
            )
        }
    }

    private fun objectKey(key: String): String {
        require(key.isNotBlank() && !key.startsWith("/")) { "Storage key must be relative: $key" }
        return PREFIX + key
    }

    companion object {
        const val SHA256_METADATA = "sha256"
        private const val NOT_FOUND = 404
        private const val CONFLICT = 409
        private const val PRECONDITION_FAILED = 412

        /** The bucket-lock prefix: `documents/<yyyy>/<MM>/<sha256>` for a document. */
        const val PREFIX = "documents/"
    }
}
