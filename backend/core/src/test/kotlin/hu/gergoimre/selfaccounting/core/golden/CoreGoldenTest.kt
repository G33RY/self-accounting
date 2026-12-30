package hu.gergoimre.selfaccounting.core.golden

import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.money.money
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.core.Books.OWN
import hu.gergoimre.selfaccounting.core.Books.invoice
import hu.gergoimre.selfaccounting.core.Books.item
import hu.gergoimre.selfaccounting.core.Books.tx
import hu.gergoimre.selfaccounting.core.Fixtures.always
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.atalany.AtalanyYearResult
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.bank.RevolutCsv
import hu.gergoimre.selfaccounting.core.classify.BankTransactionClassifier
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.InvoiceClassifier
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.classify.VatLines
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.fx.FxRate
import hu.gergoimre.selfaccounting.core.fx.MnbRateSeries
import hu.gergoimre.selfaccounting.core.fx.VatFxElection
import hu.gergoimre.selfaccounting.core.hipa.HipaEngine
import hu.gergoimre.selfaccounting.core.hipa.HipaInput
import hu.gergoimre.selfaccounting.core.hipa.HipaMethod
import hu.gergoimre.selfaccounting.core.matching.NavPaymentMatcher
import hu.gergoimre.selfaccounting.core.matching.OutOfScopeRevenueRate
import hu.gergoimre.selfaccounting.core.matching.PayableObligation
import hu.gergoimre.selfaccounting.core.matching.PaymentMatcher
import hu.gergoimre.selfaccounting.core.matching.RevenueRecognition
import hu.gergoimre.selfaccounting.core.matching.RevenueRecognizer
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.profile.InsuranceStatus
import hu.gergoimre.selfaccounting.core.profile.Period
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.reconcile.Reconciliation
import hu.gergoimre.selfaccounting.core.reconcile.StatementPeriod
import hu.gergoimre.selfaccounting.core.revision.BaseRatePeriod
import hu.gergoimre.selfaccounting.core.revision.PaymentSituation
import hu.gergoimre.selfaccounting.core.revision.SelfRevision
import hu.gergoimre.selfaccounting.core.reserve.TaxReserves
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.signals.DomesticSupply
import hu.gergoimre.selfaccounting.core.signals.Signals
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.vat.VatEngine
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import hu.gergoimre.selfaccounting.core.yearchange.VatFrequencyRules
import hu.gergoimre.selfaccounting.core.yearchange.VatYearFigures
import hu.gergoimre.selfaccounting.golden.Golden
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/**
 * Golden engine results (docs/spring-platform-adoption.md §10 step 0 (a), (d), (g)): two fixture
 * years run through the whole engine pipeline (classification, conversion, VAT per month with the
 * carry-forward chain, revenue recognition, átalány, HIPA, reconciliation, signals), plus
 * rounding-boundary and variant tables. The Money migration must reproduce every file unchanged.
 */
class CoreGoldenTest {
    private val rules = RuleBook.DEFAULT
    private val vat = VatEngine(RuleBook.DEFAULT)
    private val atalany = AtalanyEngine(rules)
    private val hipa = HipaEngine(rules)
    private val signals = Signals(rules)
    private val classifier = InvoiceClassifier(OWN, RuleBook.DEFAULT)

    /** MNB-like EUR, USD and JPY (per 100) rates for every weekday of 2026–2027, varying by day. */
    private val series = MnbRateSeries(
        generateSequence(d("2026-01-01")) { it.plusDays(1) }.takeWhile { it.year < 2028 }
            .filter { it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY }
            .flatMap { day ->
                val n = day.dayOfYear % 97
                sequenceOf(
                    FxRate(CurrencyCode.EUR, day, BigDecimal("385.00") + BigDecimal(n).movePointLeft(2) * bd(7)),
                    FxRate(CurrencyCode.USD, day, BigDecimal("352.10") + BigDecimal(n).movePointLeft(2) * bd(3)),
                    FxRate(CurrencyCode.JPY, day, BigDecimal("231.40") + BigDecimal(n).movePointLeft(2), unit = 100),
                )
            }.toList(),
    )
    private val fx = FxConverter(series, VatFxElection.MNB)

    private val owner = profile(start = d("2026-06-01"))

    private fun domesticSale(n: Int, issue: String, net: String, vatAmount: String) = invoice(
        "EV-$n",
        InvoiceDirection.OUTBOUND,
        "Example Client Kft.",
        "HU",
        listOf(item(net, vatAmount, "0.27")),
        issue = issue,
    ).copy(
        partnerHuTaxNumber = "87654321-2-13",
        customerVatStatus = CustomerVatStatus.DOMESTIC,
    )

    private fun euSale(n: Int, issue: String, net: String) = invoice(
        "EV-$n",
        InvoiceDirection.OUTBOUND,
        "Example GmbH",
        "DE",
        listOf(item(net)),
        issue = issue,
        currency = "EUR",
    ).copy(
        partnerCommunityVatNumber = "DE123456789",
        customerVatStatus = CustomerVatStatus.OTHER,
    )

    private fun domesticPurchase(n: Int, issue: String, net: String, vatAmount: String) = invoice(
        "SZ-$n",
        InvoiceDirection.INBOUND,
        "Example Bt",
        "HU",
        listOf(item(net, vatAmount, "0.27")),
        issue = issue,
    ).copy(
        partnerHuTaxNumber = "11223344-2-41",
    )

    private fun euServicePurchase(n: Int, issue: String, net: String) = invoice(
        "AI-$n",
        InvoiceDirection.INBOUND,
        "Example AI Ltd",
        "IE",
        listOf(item(net)),
        issue = issue,
        currency = "EUR",
    ).copy(
        partnerCommunityVatNumber = "IE1234567X",
    )

    private fun nonEuServicePurchase(n: Int, issue: String, net: String) = invoice(
        "US-$n", InvoiceDirection.INBOUND, "Example Cloud Inc", "US", listOf(item(net)), issue = issue, currency = "USD",
    )

    /** The fixture books: each month a domestic and an EU sale, a domestic purchase, an EU and a non-EU service. */
    private fun books(year: Int, months: IntRange): List<InvoiceFacts> = months.flatMap { m ->
        val day = { dd: Int -> "%04d-%02d-%02d".format(year, m, dd) }
        val k = year * 100 + m
        listOf(
            domesticSale(k * 10 + 1, day(3), (140_000 + m * 1_250).toString(), ((140_000 + m * 1_250) * 27 / 100).toString()),
            euSale(k * 10 + 2, day(6), "%d.%02d".format(900 + m * 17, (m * 7) % 100)),
            domesticPurchase(k * 10 + 3, day(10), (6_543 + m * 101).toString(), ((6_543 + m * 101) * 27 / 100).toString()),
            euServicePurchase(k * 10 + 4, day(14), "%d.%02d".format(20 + m, (m * 13) % 100)),
            nonEuServicePurchase(k * 10 + 5, day(20), "%d.%02d".format(12 + m, (m * 29) % 100)),
        )
    }

    private fun month(year: Int, m: Int): DateRange = YearMonth.of(year, m).let { DateRange(it.atDay(1), it.atEndOfMonth()) }

    private fun lines(invoices: List<InvoiceFacts>): List<VatLine> =
        invoices.flatMap {
            VatLines.convert(classifier.classify(it, SupplierMemory.EMPTY), fx, SupplierMemory.EMPTY, RuleBook.DEFAULT).lines
        }

    /** Monthly VAT returns of [months], each month's row 86 carried into the next month's row 82. */
    private fun vatYear(
        profile: TaxpayerProfile,
        year: Int,
        months: IntRange,
        invoices: List<InvoiceFacts>,
        opening: Money = huf(0),
    ): List<VatPeriodResult> {
        val all = lines(invoices)
        var carry = opening
        return months.map { m ->
            vat.computePeriod(profile, month(year, m), all, carry).also { carry = it.row("86").tax }
        }
    }

    /** Payments: domestic sales paid in full 5 days later (one half-paid), EU sales in EUR 4 days later. */
    private fun credits(invoices: List<InvoiceFacts>): List<BankTransaction> = invoices.filter { it.direction == InvoiceDirection.OUTBOUND }
        .mapIndexed { i, inv ->
            val gross = inv.items.map { it.netAmount + it.vatAmount }.sum(inv.currency).amount
            val paid = if (i % 7 == 3) gross.divide(bd(2)) else gross
            if (inv.currency == CurrencyCode.HUF) {
                tx("Payment from EXAMPLE CLIENT KFT.", paid.toPlainString(), date = inv.issueDate.plusDays(5).toString())
            } else {
                tx(
                    "Payment from EXAMPLE GMBH",
                    paid.toPlainString(),
                    date = inv.issueDate.plusDays(4).toString(),
                    currency = inv.currency.code,
                )
            }
        }

    private fun recognise(
        profile: TaxpayerProfile,
        invoices: List<InvoiceFacts>,
        policy: OutOfScopeRevenueRate = OutOfScopeRevenueRate.VAT_CONVERSION_RATE,
    ) = credits(invoices).let { credits ->
        val bank = BankTransactionClassifier(rules, ownAccountNames = setOf("HUF Pro"))
        val classified = credits.map {
            bank.classify(it, SupplierMemory.EMPTY, knownCustomers = setOf("EXAMPLE CLIENT KFT.", "EXAMPLE GMBH"))
        }
        val matches = PaymentMatcher(SupplierMemory.EMPTY)
            .matchCredits(credits, invoices.filter { it.direction == InvoiceDirection.OUTBOUND })
            .matches
        RevenueRecognizer(fx, policy).recognise(
            profile,
            classified,
            matches,
            invoices.map { classifier.classify(it, SupplierMemory.EMPTY) },
        )
    }

    @Test
    fun `fixture year 2026, June start - VAT, revenue, átalány, HIPA`() {
        val invoices = books(2026, 6..12)
        Golden.verify("core/2026/vat-lines", lines(invoices))
        Golden.verify("core/2026/vat-returns", vatYear(owner, 2026, 6..12, invoices))
        val revenue = recognise(owner, invoices)
        Golden.verify("core/2026/revenue", revenue)
        Golden.verify("core/2026/revenue-credit-date-rate", recognise(owner, invoices, OutOfScopeRevenueRate.entries.last()))
        val year = atalany.computeYear(owner, 2026, revenue.items)
        Golden.verify("core/2026/atalany", year)
        val total = revenue.items.map { it.netAmountHuf }.sum(CurrencyCode.HUF)
        Golden.verify("core/2026/hipa", hipa.compute(owner, HipaInput(2026, total, HipaMethod.BANDED, huf(0), false)))
    }

    @Test
    fun `fixture year 2027, full year with an opening carry-forward`() {
        val invoices = books(2027, 1..12)
        val returns = vatYear(owner, 2027, 1..12, invoices, opening = huf(7_000))
        Golden.verify("core/2027/vat-returns", returns)
        val revenue = recognise(owner, invoices)
        Golden.verify("core/2027/revenue", revenue)
        val year = atalany.computeYear(owner, 2027, revenue.items)
        Golden.verify("core/2027/atalany", year)
        val total = revenue.items.map { it.netAmountHuf }.sum(CurrencyCode.HUF)
        Golden.verify("core/2027/hipa", hipa.compute(owner, HipaInput(2027, total, HipaMethod.BANDED, huf(29_315), false)))

        verifyReconciliation2027(invoices, returns, revenue, year)
        verifySelfRevision2027(invoices, returns, revenue, year)
    }

    /** Reconciliation over the 2027 books: payments, the March return against NAV, the VAT debits against the payables. */
    private fun verifyReconciliation2027(
        invoices: List<InvoiceFacts>,
        returns: List<VatPeriodResult>,
        revenue: RevenueRecognition,
        year: AtalanyYearResult,
    ) {
        val credits = credits(invoices)
        val outbound = invoices.filter { it.direction == InvoiceDirection.OUTBOUND }
        val matched = PaymentMatcher(SupplierMemory.EMPTY).matchCredits(credits, outbound)
        val march = month(2027, 3)
        val navLines = lines(invoices)
        val payables = returns.mapIndexed { i, r ->
            PayableObligation(
                "vat-2027-${i + 1}",
                TaxType.VAT,
                r.payable,
                YearMonth.of(2027, i + 1).plusMonths(1).atDay(20),
                Text("", emptyMap(), "ÁFA 2027-${i + 1}"),
            )
        }
        val vatDebits = payables.take(6).mapIndexed { i, p ->
            val amount = if (i == 2) p.amount - huf(1_000) else p.amount
            BankTransactionClassifier(rules, setOf("HUF Pro")).classify(
                tx(
                    "To NAV Általános forgalmi adó bevételi számla",
                    "-${amount.amount.toPlainString()}",
                    date = p.dueDate.minusDays(if (i == 4) -3 else 2).toString(),
                ),
                SupplierMemory.EMPTY,
            )
        }
        val navPayments = NavPaymentMatcher.match(vatDebits, payables)
        Golden.verify(
            "core/2027/reconciliation",
            mapOf(
                "outboundPaidOrOpen" to Reconciliation.outboundInvoicesPaidOrOpen(outbound, matched, d("2027-12-31")),
                "vatReturnMatchesNav" to
                    Reconciliation.vatReturnMatchesNavInvoices(vat, owner, march, returns[2].rows, navLines),
                "navPayments" to navPayments,
                "navPaymentsMatchPayables" to Reconciliation.navPaymentsMatchPayables(navPayments, d("2027-08-31")),
                "atalanyRevenueMatchesCredits" to Reconciliation.atalanyRevenueMatchesCredits(year, revenue.items),
            ),
        )
    }

    /** Self-revision: March 2027 recomputed with a late sale and a forgotten purchase, and Q1 with a missed revenue item. */
    private fun verifySelfRevision2027(
        invoices: List<InvoiceFacts>,
        returns: List<VatPeriodResult>,
        revenue: RevenueRecognition,
        year: AtalanyYearResult,
    ) {
        val march = month(2027, 3)
        val navLines = lines(invoices)
        val late = lines(
            listOf(
                domesticSale(9_001, "2027-03-28", "100000", "27000"),
                domesticPurchase(9_002, "2027-03-29", "20000", "5400"),
            ),
        )
        val recomputed = vat.computePeriod(owner, march, navLines + late, returns[1].row("86").tax)
        val missed = revenue.items + RevenueItem(d("2027-02-15"), huf(1_000_000), bd("0.45"), "late")
        Golden.verify(
            "core/2027/self-revision",
            mapOf(
                "vat" to SelfRevision.diffVat(returns[2], recomputed),
                "quarter" to SelfRevision.diffQuarter(
                    year.quarters.first { it.quarter == Quarter(2027, 1) },
                    atalany.computeYear(owner, 2027, missed).quarters.first { it.quarter == Quarter(2027, 1) },
                ),
            ),
        )
    }

    @Test
    fun `VAT rounding boundaries and special returns`() {
        val nov = month(2026, 11)
        fun line(id: String, t: VatTreatment, net: String, tax: String, eu: String? = null) =
            VatLine(id, d("2026-11-10"), t, huf(net), bd("0.27"), huf(tax), eu)
        val boundary = listOf("499", "499.5", "500", "500.5", "1499.49", "1499.5", "-499.5", "-500", "-1500.5", "1234567.89")
        Golden.verify(
            "core/boundaries/vat-rows",
            boundary.associateWith { net ->
                vat.computePeriod(
                    owner,
                    nov,
                    listOf(
                        line("s", VatTreatment.DOMESTIC_SALE, net, net),
                        line("e", VatTreatment.EU_B2B_SERVICE_SALE, net, "0", "DE 123456789"),
                    ),
                ).rows
            },
        )
        val exempt = profile(start = d("2026-06-01"), vatStatus = always(d("2026-06-01"), VatStatus.SMALL_BUSINESS_EXEMPT))
        Golden.verify(
            "core/boundaries/vat-special",
            mapOf(
                "nil" to vat.computePeriod(owner, nov, emptyList()),
                "claimCarried" to vat.computePeriod(
                    owner,
                    nov,
                    listOf(line("p", VatTreatment.DOMESTIC_PURCHASE, "100000", "27000")),
                    huf(12_000),
                ),
                "exemptWithEuPurchase" to vat.computePeriod(
                    exempt,
                    nov,
                    listOf(line("ai", VatTreatment.EU_SERVICE_PURCHASE, "52000", "0", "IE1234567X")),
                ),
                "creditNote" to vat.computePeriod(owner, nov, listOf(line("cn", VatTreatment.DOMESTIC_SALE, "-120000", "-32400"))),
            ),
        )
    }

    @Test
    fun `átalány variants - main job, part-month status changes, suspension, own benefit`() {
        fun year(insurance: List<Period<InsuranceStatus>>, revenue: List<Pair<String, String>>) =
            atalany.computeYear(
                profile(start = d("2026-01-01"), insurance = insurance),
                2026,
                revenue.map { (date, amount) -> RevenueItem(d(date), huf(amount), bd("0.45"), "r-$date") },
            )
        val r = listOf("2026-02-10" to "1500000.5", "2026-05-10" to "1499999.5", "2026-08-10" to "1500000", "2026-11-10" to "2500001")
        Golden.verify(
            "core/boundaries/atalany",
            mapOf(
                "secondJob" to year(always(d("2026-01-01"), InsuranceStatus.SECONDARY_JOB), r),
                "mainJob" to year(always(d("2026-01-01"), InsuranceStatus.MAIN_JOB), r),
                "mainJobNoRevenue" to year(always(d("2026-01-01"), InsuranceStatus.MAIN_JOB), emptyList()),
                "switchMidMonth" to year(
                    listOf(
                        Period(DateRange(d("2026-01-01"), d("2026-11-10")), InsuranceStatus.SECONDARY_JOB),
                        Period(DateRange(d("2026-11-11"), null), InsuranceStatus.MAIN_JOB),
                    ),
                    r,
                ),
                "partlySuspended" to year(
                    listOf(
                        Period(DateRange(d("2026-01-01"), d("2026-03-14")), InsuranceStatus.MAIN_JOB),
                        Period(DateRange(d("2026-03-15"), d("2026-05-31")), InsuranceStatus.SUSPENDED),
                        Period(DateRange(d("2026-06-01"), null), InsuranceStatus.MAIN_JOB),
                    ),
                    r,
                ),
                "ownBenefit" to year(
                    listOf(
                        Period(DateRange(d("2026-01-01"), d("2026-06-17")), InsuranceStatus.MAIN_JOB),
                        Period(DateRange(d("2026-06-18"), null), InsuranceStatus.OWN_BENEFIT),
                    ),
                    r,
                ),
            ),
        )
    }

    @Test
    fun `HIPA variants`() {
        fun h(
            profile: TaxpayerProfile,
            year: Int,
            revenue: String,
            advance: String = "0",
            refund: Boolean = false,
            method: HipaMethod = HipaMethod.BANDED,
        ) = hipa.compute(profile, HipaInput(year, huf(revenue), method, huf(advance), refund))
        val full = profile(start = d("2026-01-01"))
        Golden.verify(
            "core/boundaries/hipa",
            mapOf(
                "juneStart" to h(owner, 2026, "5000000"),
                "juneStartOverLimit" to h(owner, 2026, "15000000"),
                "band12M" to h(full, 2026, "12000000"),
                "band12Mplus1" to h(full, 2026, "12000001"),
                "band25M" to h(full, 2026, "25000000"),
                "halfForint" to h(profile(start = d("2026-03-17")), 2026, "7777777.5"),
                "advanceOverpaidRefund" to h(full, 2027, "3000000", advance = "90000", refund = true),
                "advanceOverpaidNoRefund" to h(full, 2027, "3000000", advance = "90000"),
                "general" to h(full, 2027, "3000000", method = HipaMethod.entries.last()),
                "endedMidYear" to h(profile(start = d("2026-01-01"), end = d("2027-08-31")), 2027, "4000000", advance = "20000"),
            ),
        )
    }

    @Test
    fun `self-revision surcharges`() {
        val rates = listOf(BaseRatePeriod(d("2024-09-25"), bd("6.50")), BaseRatePeriod(d("2026-08-05"), bd("13.00")))
        Golden.verify(
            "core/boundaries/surcharge",
            PaymentSituation.entries.flatMap { situation ->
                listOf(false, true).flatMap { repeated ->
                    listOf("1", "99999.5", "100000", "-5000").map { amount ->
                        listOf(
                            amount,
                            repeated,
                            situation,
                            SelfRevision.surcharge(huf(amount), d("2026-07-20"), d("2026-08-19"), rates, repeated, situation),
                        )
                    }
                }
            },
        )
    }

    @Test
    fun `signals and their money figures`() {
        val cap = atalany.computeYear(owner, 2026, emptyList()).revenueCap
        val revenue = listOf("2027-01-15" to 1_200_000L, "2027-02-20" to 2_400_000L, "2027-03-25" to 1_800_000L)
            .map { (date, n) -> RevenueItem(d(date), huf(n), bd("0.45"), "r-$date") }
        val fullYear = profile(start = d("2026-01-01"))
        Golden.verify(
            "core/signals",
            mapOf(
                "capUsage" to listOf("9000000", "12000000", "18200000", "21600000", "22710971").associateWith {
                    signals.atalanyCapUsage(2026, huf(it), cap)
                },
                "taxFreePartUsedUp" to listOf("1", "0").associateWith { signals.taxFreePartUsedUp(2026, huf(it)) },
                "vatExemptionLimit" to mapOf(
                    "upTo18m" to signals.vatExemptionLimit(2027, listOf(DomesticSupply(d("2027-05-01"), "INV-1", huf(17_999_999)))),
                    "crossing" to signals.vatExemptionLimit(
                        2027,
                        listOf(
                            DomesticSupply(d("2027-05-01"), "INV-1", huf(17_000_000)),
                            DomesticSupply(d("2027-06-01"), "INV-2", huf(1_500_000)),
                        ),
                    ),
                    "proRated" to signals.vatExemptionLimit(
                        2027,
                        listOf(DomesticSupply(d("2027-08-01"), "INV-1", huf(9_000_000))),
                        registeredOn = d("2027-07-01"),
                    ),
                ),
                "frequencyOutlook" to signals.vatFrequencyOutlook(
                    fullYear, d("2027-06-30"), VatFilingFrequency.QUARTERLY,
                    VatYearFigures(2027, huf(1_050_000), huf(6_000_000), 181), VatYearFigures(2026, huf(200_000), huf(3_000_000), 365),
                ),
                "reserve" to listOf("2027-01-31", "2027-03-31", "2027-04-01").associateWith {
                    signals.reserve(
                        TaxReserves(rules).on(
                            fullYear,
                            d(it),
                            revenue,
                            unpaidReturns = huf(250_000),
                            vatSoFar = huf(40_000),
                            hipaAdvancePaid = huf(12_345),
                        ),
                    )
                },
                "provisionalRules" to listOf(2026, 2027, 2030).associateWith { signals.provisionalRulesInUse(it) },
            ),
        )
    }

    @Test
    fun `VAT frequency rules and tax-year derived values`() {
        val y26 = rules.forYear(2026)
        Golden.verify(
            "core/vat-frequency",
            mapOf(
                "forYear" to listOf(
                    VatFrequencyRules.forYear(2027, y26, 2026, null, true),
                    VatFrequencyRules.forYear(
                        2028,
                        rules.forYear(2027),
                        2026,
                        VatYearFigures(2026, huf(200_000), huf(3_000_000), 214),
                        false,
                    ),
                    VatFrequencyRules.forYear(
                        2028,
                        rules.forYear(2027),
                        2025,
                        VatYearFigures(2026, huf(1_200_000), huf(9_000_000), 365),
                        false,
                    ),
                    VatFrequencyRules.forYear(
                        2028,
                        rules.forYear(2027),
                        2020,
                        VatYearFigures(2026, huf(250_001), huf(9_000_000), 100),
                        true,
                    ),
                ),
                "inYearSwitch" to VatFilingFrequency.entries.associateWith { f ->
                    listOf("0", "1000000", "250000", "-5").map { VatFrequencyRules.inYearSwitch(f, y26, huf(it), huf(60_000_000), false) }
                },
            ),
        )
        Golden.verify(
            "core/tax-years",
            listOf(2026, 2027).filter(rules::has).associateWith { year ->
                val r = rules.forYear(year)
                mapOf(
                    "rules" to r,
                    "taxFreeIncome" to r.taxFreeIncome,
                    "generalCostRatio" to r.generalCostRatio,
                    "revenueCap" to r.atalanyRevenueCap,
                    "minimumBase" to r.mainJobMinimumBase(false),
                    "minimumBaseQualified" to r.mainJobMinimumBase(true),
                    "provisional" to r.provisionalInputs(),
                )
            },
        )
    }

    @Test
    fun `bank import and fingerprints, scale-sensitive`() {
        val header = "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance"
        val navDebit = "Transfer,Pro,2026-11-20 10:00:00,2026-11-20 10:00:01," +
            "To NAV Általános forgalmi adó bevételi számla,-28000.0,0.00,HUF,COMPLETED,106950.00"
        val csv = """
            $header
            CASHBACK,Pro,2026-11-02 03:04:05,2026-11-02 03:04:05,Pro Cashback,412.37,0.00,HUF,COMPLETED,1000.00
            Deposit,Pro,2026-11-04 10:11:12,2026-11-04 10:11:13,Payment from EXAMPLE CLIENT KFT.,152400.00,0.00,HUF,COMPLETED,153400.00
            Transfer,Pro,2026-11-06 14:20:30,2026-11-06 14:20:31,To Example Bt,-12000.00,0.00,HUF,COMPLETED,141400.00
            Card Payment,Pro,2026-11-09 09:15:00,2026-11-10 11:30:45,SHOP,-6450.00,0.00,HUF,COMPLETED,134950.00
            $navDebit
            Transfer,Pro,2026-12-14 18:22:33,2026-12-14 18:22:33,To HUF Pro,25000,0.00,HUF,COMPLETED,131950.00
        """.trimIndent()
        val parsed = RevolutCsv.parse(csv)
        Golden.verify("core/bank/import", parsed)
        Golden.verify("core/bank/fingerprints", parsed.transactions.map { it.dedupeKey })
        val classifier = BankTransactionClassifier(rules, ownAccountNames = setOf("HUF Pro"))
        Golden.verify(
            "core/bank/classification",
            parsed.transactions.map { classifier.classify(it, SupplierMemory.EMPTY, setOf("EXAMPLE CLIENT KFT.")) },
        )
        Golden.verify(
            "core/bank/continuity",
            Reconciliation.statementContinuity(
                listOf(StatementPeriod("Revolut Pro", "HUF", d("2026-11-01"), d("2026-12-31"), parsed.transactions)),
                YearMonth.of(2026, 11), YearMonth.of(2026, 12),
            ),
        )
    }

    @Test
    fun `MNB conversions`() {
        val dates = listOf("2026-11-06", "2026-11-07", "2026-11-09", "2027-01-01", "2027-06-30")
        Golden.verify(
            "core/fx/conversions",
            listOf("EUR", "USD", "JPY").associateWith { c ->
                dates.associateWith { date ->
                    when (val lookup = series.rateInForce(CurrencyCode.of(c), d(date))) {
                        is hu.gergoimre.selfaccounting.core.fx.RateLookup.Found -> mapOf(
                            "lookup" to lookup,
                            "perUnit" to lookup.rate.perUnit,
                            "amounts" to
                                listOf("1", "0.01", "1000.00", "1234.567", "-99.99").associateWith { lookup.rate.toHuf(money(it, c)) },
                        )
                        else -> mapOf("lookup" to lookup)
                    }
                }
            },
        )
        val sale = invoice(
            "EV-FX",
            InvoiceDirection.OUTBOUND,
            "Example GmbH",
            "DE",
            listOf(item("1000.00"), item("333.33", id = "2", kind = SupplyKind.GOODS)),
            issue = "2026-11-10",
            currency = "EUR",
        ).copy(
            partnerCommunityVatNumber = "DE123456789",
            customerVatStatus = CustomerVatStatus.OTHER,
            taxPointDate = LocalDate.parse("2026-11-08"),
        )
        Golden.verify(
            "core/fx/invoice-lines",
            VatLines.convert(classifier.classify(sale, SupplierMemory.EMPTY), fx, SupplierMemory.EMPTY, RuleBook.DEFAULT),
        )
    }
}
