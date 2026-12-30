package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.platform.core.paging.CursorCodec
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.Base64

/** The signer of list cursors (D5), from `app.paging.*`; the app does not start without a usable key. */
@Configuration
class PagingConfiguration {
    @Bean
    fun cursorCodec(props: AppProperties): CursorCodec =
        CursorCodec(
            currentKey = key("APP_CURSOR_KEY", props.paging.cursorKey),
            previousKeys =
                listOfNotNull(
                    props.paging.previousCursorKey
                        .takeIf { it.isNotBlank() }
                        ?.let { key("APP_PREVIOUS_CURSOR_KEY", it) },
                ),
        )

    private fun key(
        variable: String,
        base64: String,
    ): ByteArray {
        check(base64.isNotBlank()) { "$variable is not set: 32 random bytes in base64 (openssl rand -base64 32)" }
        val bytes =
            try {
                Base64.getDecoder().decode(base64.trim())
            } catch (e: IllegalArgumentException) {
                throw IllegalStateException("$variable is not base64", e)
            }
        check(bytes.size >= MIN_KEY_BYTES) { "$variable must hold at least $MIN_KEY_BYTES bytes, has ${bytes.size}" }
        return bytes
    }

    private companion object {
        /** HMAC-SHA256 keys shorter than its output weaken it (RFC 2104 §3). */
        const val MIN_KEY_BYTES = 32
    }
}
