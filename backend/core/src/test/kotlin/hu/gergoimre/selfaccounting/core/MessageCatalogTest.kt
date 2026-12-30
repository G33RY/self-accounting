package hu.gergoimre.selfaccounting.core

import hu.gergoimre.selfaccounting.core.Fixtures.always
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.bank.Csv
import hu.gergoimre.selfaccounting.core.bank.CsvFormatException
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.util.Locale

private val HUNGARIAN = Locale.forLanguageTag("hu")

class MessageCatalogTest {
    private val outer = Template("test.outer", "{inner}, then {list}")
    private val inner = Template("test.inner", "inner {n}")

    @Test
    fun `a nested text and a list of texts are rendered in the catalog's language`() {
        val text = outer.text("inner" to inner.text("n" to 1), "list" to TextList(listOf(inner.text("n" to 2), inner.text("n" to 3))))
        val catalog = MessageCatalog(mapOf("test.outer" to "{inner} majd {list}", "test.inner" to "belső {n}"), HUNGARIAN)

        text.english shouldBe "inner 1, then inner 2; inner 3"
        catalog.render(text) shouldBe "belső 1 majd belső 2; belső 3"
    }

    @Test
    fun `a key missing from the catalog falls back to English, an unknown placeholder stays visible`() {
        val text = inner.text("n" to 1)

        MessageCatalog(emptyMap(), HUNGARIAN).render(text) shouldBe "inner 1"
        MessageCatalog(mapOf("test.inner" to "{n} és {m}"), HUNGARIAN).render(text) shouldBe "1 és {m}"
    }

    @Test
    fun `a nested key that is missing renders that part in English`() {
        val text = outer.text("inner" to inner.text("n" to 1), "list" to TextList(emptyList()))

        MessageCatalog(mapOf("test.outer" to "{inner} majd {list}"), HUNGARIAN).render(text) shouldBe "inner 1 majd "
    }

    @Test
    fun `overlapping profile periods are reported per attribute`() {
        val owner =
            profile(start = d("2026-01-01")).let {
                it.copy(vatFrequency = it.vatFrequency + always(d("2026-06-01"), VatFilingFrequency.QUARTERLY))
            }

        owner.validate().single().hu() shouldBe "áfabevallási gyakoriság: a 2026-06-01 kezdetű időszak átfedi a 2026-01-01 kezdetűt"
        owner.overlapIssues().single().let {
            it.code shouldBe "PROFILE_OVERLAP"
            it.hu() shouldBe "áfabevallási gyakoriság: a 2026-06-01 kezdetű időszak átfedi a 2026-01-01 kezdetűt"
        }
    }

    @Test
    fun `a malformed CSV names the line in both languages`() {
        val error = shouldThrow<CsvFormatException> { Csv.parse("a,b\n\"open,c") }

        error.problem.hu() shouldContain "2. sor"
        error.problem.english shouldContain "2"
    }
}
