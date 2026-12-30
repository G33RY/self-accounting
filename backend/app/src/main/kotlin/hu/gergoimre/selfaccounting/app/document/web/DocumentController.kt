package hu.gergoimre.selfaccounting.app.document.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.document.api.Document
import hu.gergoimre.selfaccounting.app.document.api.DocumentAuthorities
import hu.gergoimre.selfaccounting.app.document.api.DocumentError
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.document.api.UnsupportedFileException
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.nio.charset.StandardCharsets
import java.util.UUID

data class UploadResult(
    /** Null when the file was not stored ([error] says why). */
    val documentId: DocumentId?,
    val duplicate: Boolean,
    val fileName: String?,
    val error: Text?,
)

@RestController
@RequestMapping("/api/v1/documents")
class DocumentController(
    private val documents: DocumentService,
) {
    /** PWA share target and the upload button: one or more files in the `files` part. */
    @RequiresIdempotencyKey
    @HasAuthority(DocumentAuthorities.UPLOAD)
    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun upload(
        @RequestPart("files") files: List<MultipartFile>,
    ): List<UploadResult> {
        if (files.isEmpty()) throw DocumentError.NO_FILE.exception()
        val actor = Actor.current()
        return files.map { file ->
            try {
                val result =
                    documents.store(
                        IncomingFile(file.bytes, file.originalFilename, file.contentType),
                        DocumentSource.UPLOAD,
                        null,
                        actor,
                    )
                UploadResult(result.document.id, result.duplicate, file.originalFilename, null)
            } catch (e: UnsupportedFileException) {
                UploadResult(null, false, file.originalFilename, e.text)
            }
        }
    }

    @HasAuthority(DocumentAuthorities.READ)
    @GetMapping
    fun list(
        @RequestParam(required = false) status: DocumentStatus?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "${Pages.DEFAULT_SIZE}") size: Int,
    ): PageResponse<Document> = documents.page(status, cursor, size)

    @HasAuthority(DocumentAuthorities.READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): Document = documents.get(DocumentId(id))

    @HasAuthority(DocumentAuthorities.READ)
    @GetMapping("/{id}/file")
    fun file(
        @PathVariable id: UUID,
    ): ResponseEntity<ByteArray> {
        val (doc, bytes) = documents.content(DocumentId(id))
        return ResponseEntity
            .ok()
            .contentType(MediaType.parseMediaType(doc.mimeType))
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition
                    .inline()
                    .filename(doc.fileName ?: "document-$id", StandardCharsets.UTF_8)
                    .build()
                    .toString(),
            ).header("X-Content-Type-Options", "nosniff")
            .body(bytes)
    }
}
