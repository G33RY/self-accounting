package hu.gergoimre.selfaccounting.app.document.internal.storage

import hu.gergoimre.selfaccounting.app.document.api.DocumentStorage
import hu.gergoimre.selfaccounting.app.document.api.StorageException
import hu.gergoimre.selfaccounting.app.document.api.StoredObjectMissingException
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Filesystem storage for development and tests. */
class LocalDocumentStorage(
    private val root: Path,
) : DocumentStorage {
    override fun put(
        key: String,
        bytes: ByteArray,
        contentType: String,
    ) {
        val sha = DocumentStorage.requireContentAddressed(key, bytes)
        val target = resolve(key)
        if (Files.exists(target)) {
            // Same rule as R2's bucket lock: an existing key is never rewritten.
            if (sha256Hex(Files.readAllBytes(target)) != sha) throw StorageException("$key already exists with different content")
            return
        }
        Files.createDirectories(target.parent)
        val tmp = Files.createTempFile(target.parent, ".upload", ".tmp")
        Files.write(tmp, bytes)
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE)
    }

    override fun get(key: String): ByteArray {
        val path = resolve(key)
        if (!Files.exists(path)) throw StoredObjectMissingException(key)
        return Files.readAllBytes(path)
    }

    override fun exists(key: String): Boolean = Files.exists(resolve(key))

    private fun resolve(key: String): Path {
        val path = root.resolve(key).normalize()
        require(path.startsWith(root.normalize())) { "Storage key escapes the root: $key" }
        return path
    }
}
