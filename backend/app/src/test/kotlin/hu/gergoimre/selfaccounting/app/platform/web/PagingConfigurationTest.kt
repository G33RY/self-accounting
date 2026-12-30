package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.util.Base64

class PagingConfigurationTest {
    private fun codec(
        key: String,
        previous: String = "",
    ) = PagingConfiguration().cursorCodec(AppProperties(paging = AppProperties.Paging(key, previous)))

    private fun base64(bytes: Int) = Base64.getEncoder().encodeToString(ByteArray(bytes) { 3 })

    @Test
    fun `the app does not start without a cursor key, and says which variable to set`() {
        shouldThrow<IllegalStateException> { codec("") }.message shouldContain "APP_CURSOR_KEY"
    }

    @Test
    fun `a cursor key that is not base64 or shorter than 32 bytes stops the start`() {
        shouldThrow<IllegalStateException> { codec("not base64!") }.message shouldContain "APP_CURSOR_KEY"
        shouldThrow<IllegalStateException> { codec(base64(16)) }.message shouldContain "32"
        shouldThrow<IllegalStateException> { codec(base64(32), previous = base64(8)) }.message shouldContain "APP_PREVIOUS_CURSOR_KEY"
    }

    @Test
    fun `a 32-byte key and an optional previous key are accepted`() {
        codec(base64(32))
        codec(base64(32), previous = base64(48))
    }
}
