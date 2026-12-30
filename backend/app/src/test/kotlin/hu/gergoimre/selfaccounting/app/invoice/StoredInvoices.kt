package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.GoodsOrServices
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.NavReport
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/** A stored invoice line at [rate] (27% by default), for unit tests. */
fun storedLine(
    net: String,
    vat: String,
    rate: String = "0.27",
) = InvoiceLine(1, "Hosting", bd(rate), bd(net), bd(vat), bd(net) + bd(vat), null, null, null, BigDecimal.ONE, null)

/** A correct domestic purchase by the owner (NAV's adószám stands in for the owner's). */
fun storedPurchase() =
    Invoice(
        id = InvoiceId(UUID.fromString("0190a4b2-7c00-7000-8000-000000000001")),
        direction = InvoiceDirection.INBOUND,
        source = InvoiceSourceKind.UPLOAD,
        documentId = DocumentId(UUID.fromString("0190a4b2-7c00-7000-8000-000000000002")),
        invoiceNumber = "H-1",
        navInvoiceNumber = null,
        supplierName = "Hosting Kft",
        supplierTaxNumber = "10773381-2-44",
        supplierEuVatNumber = null,
        supplierCountry = "HU",
        customerName = "Saját EV",
        customerTaxNumber = "15789934-2-51",
        customerEuVatNumber = null,
        customerCountry = "HU",
        issueDate = LocalDate.parse("2026-12-01"),
        deliveryDate = LocalDate.parse("2026-12-01"),
        paymentDueDate = LocalDate.parse("2026-12-09"),
        currency = "HUF",
        netAmount = bd(10_000),
        vatAmount = bd(2_700),
        grossAmount = bd(12_700),
        netHuf = huf(10_000),
        vatHuf = huf(2_700),
        grossHuf = huf(12_700),
        fxRate = null,
        fxRateDate = null,
        fxRateSource = null,
        goodsOrServices = GoodsOrServices.SERVICES,
        reverseChargeText = null,
        status = InvoiceStatus.NEEDS_REVIEW,
        classificationStatus = ClassificationStatus.CLASSIFIED,
        classificationReasons = emptyList(),
        dedupeKey = null,
        lines = listOf(storedLine("10000", "2700")),
        nav = NavReport(null, null, null, null, null),
        customerVatStatus = null,
        periodicSettlement = false,
        sourceIssues = emptyList(),
        verification = Verification.AI_UNVERIFIED,
        verifiedAt = null,
        verifiedBy = null,
        fieldSources = emptyMap(),
        claudeValues = null,
        navValues = null,
        extractionMeta = null,
        createdAt = OffsetDateTime.parse("2026-12-01T10:00:00+01:00"),
        updatedAt = OffsetDateTime.parse("2026-12-01T10:00:00+01:00"),
        version = 0,
    )
