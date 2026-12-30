package hu.gergoimre.selfaccounting.app.document.internal.storage

import hu.gergoimre.selfaccounting.app.document.api.DocumentStorage
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import java.net.URI
import java.nio.file.Path
import java.time.Duration

@Configuration
class StorageConfig {
    @Bean
    fun documentStorage(props: AppProperties): DocumentStorage =
        when (props.storage.kind.lowercase()) {
            "local" -> {
                LocalDocumentStorage(Path.of(props.storage.localDir).toAbsolutePath())
            }

            "r2" -> {
                val r2 = props.storage.r2
                val missing =
                    listOf(
                        "R2_ENDPOINT" to r2.endpoint,
                        "R2_BUCKET" to r2.bucket,
                        "R2_ACCESS_KEY_ID" to r2.accessKeyId,
                        "R2_SECRET_ACCESS_KEY" to r2.secretAccessKey,
                    ).filter { it.second.isBlank() }
                        .map { it.first }
                require(missing.isEmpty()) { "STORAGE_KIND=r2 needs $missing (or set STORAGE_KIND=local)" }
                val client =
                    S3Client
                        .builder()
                        .endpointOverride(URI.create(r2.endpoint))
                        .region(Region.of("auto"))
                        .forcePathStyle(true)
                        .credentialsProvider(
                            StaticCredentialsProvider.create(AwsBasicCredentials.create(r2.accessKeyId, r2.secretAccessKey)),
                        )
                        // R2 rejects the SDK's default flexible checksums on some operations; send them only when S3 requires them.
                        .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                        .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                        .overrideConfiguration(
                            ClientOverrideConfiguration
                                .builder()
                                .apiCallTimeout(API_CALL_TIMEOUT)
                                .apiCallAttemptTimeout(API_CALL_ATTEMPT_TIMEOUT)
                                .build(),
                        ).build()
                R2DocumentStorage(client, r2.bucket)
            }

            else -> {
                throw IllegalArgumentException("STORAGE_KIND must be r2 or local, was '${props.storage.kind}'")
            }
        }

    private companion object {
        /** A whole R2 call, retries included. */
        val API_CALL_TIMEOUT: Duration = Duration.ofSeconds(60)
        val API_CALL_ATTEMPT_TIMEOUT: Duration = Duration.ofSeconds(20)
    }
}
