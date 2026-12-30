package hu.gergoimre.selfaccounting.nav.golden

import hu.gergoimre.selfaccounting.golden.Golden
import hu.gergoimre.selfaccounting.nav.Samples
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataCodec
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataMapper
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDirection
import org.junit.jupiter.api.Test

/** Golden NAV invoice projections (docs/spring-platform-adoption.md §10 step 0 (e)) of every NAV sample, both directions. */
class NavGoldenTest {
    private val samples =
        listOf(
            "data-belfoldi-egyszerusitett-szamla.xml",
            "data-belfoldi-ertekesites-tobb-afa-tipus.xml",
            "data-modositas-es-ervenytelenites-1.xml",
            "data-tagorszagi-devizas-szamla.xml",
        )

    @Test
    fun `every NAV sample maps to the same invoice`() {
        for (sample in samples) {
            val data = InvoiceDataCodec.decode(Samples.bytes(sample), compressed = false)
            Golden.verify(
                "nav/${sample.removeSuffix(".xml")}",
                InvoiceDirection.entries.associateWith { InvoiceDataMapper.toNavInvoices(data, it) },
            )
        }
    }
}
