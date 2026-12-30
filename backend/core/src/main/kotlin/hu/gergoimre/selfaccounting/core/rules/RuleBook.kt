package hu.gergoimre.selfaccounting.core.rules

import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.time.MissingRulesException
import hu.gergoimre.selfaccounting.core.time.WorkCalendarYear
import hu.gergoimre.selfaccounting.core.time.WorkingDays
import java.math.BigDecimal
import java.time.LocalDate
import java.time.MonthDay

/**
 * The yearly rule books. Adding a year means adding one [TaxYearRules] here; nothing else in the
 * engines changes. Sources are the notes in research_notes/.
 */
class RuleBook(
    private val years: Map<Int, TaxYearRules>,
    /**
     * Null while the statute text is unconfirmed: the secondary sources disagree on the formula, a
     * 5,000 Ft cap and rounding to 1,000 Ft, so a self-check that needs it is blocked, never guessed.
     */
    val selfCheckSurcharge: SelfCheckSurchargeRule? = null,
) {
    fun forYear(year: Int): TaxYearRules = years[year] ?: throw MissingRulesException("No rule book for tax year $year")

    fun has(year: Int): Boolean = year in years

    /** The tax years this rule book covers, ascending. */
    val taxYears: List<Int> get() = years.keys.sorted()

    val workingDays: WorkingDays = WorkingDays(years.mapValues { it.value.workCalendar })

    companion object {
        private const val NAV_100 = "NAV információs füzet 100 (2026), https://nav.gov.hu/ugyfeliranytu/nezzen-utana/inf_fuz/2026"
        private const val NAV_03 = "NAV információs füzet 03 (2026-08-31)"
        private const val SZJA_TV = "Szja tv. 53. § (1) a), https://njt.hu/jogszabaly/1995-117-00-00"
        private const val LXXX_2026 =
            "2026. évi LXXX. tv. 126. § indokolása (50% nem lép hatályba), https://njt.jog.gov.hu/jogszabaly/2026-80-00-00"
        private const val MIN_WAGE_2027 =
            "Bejelentett megállapodás 2026-11-19, rendelet 2026-12-23-ig nem jelent meg, " +
                "https://hovege.hu/munkaugyek/2026/12/23/minimalber-es-garantalt-berminimum-2027/"
        private const val AFA_TV_188 = "Áfa tv. 188. § (2), https://net.jogtar.hu/jogszabaly?docid=a0700127.tv"
        private const val ART_2_MELL = "Art. 2. melléklet I. B) 3.1, https://net.jogtar.hu/jogszabaly?docid=a1700150.tv"
        private const val HTV_39A =
            "Htv. 39/A. § (1)–(2), https://njt.hu/jogszabaly/1990-100-00-00 (szöveg a Jogtárban ellenőrizve 2026-12-27)"
        private const val ACCOUNTS = "NAV 03 füzet (2026): SZJA, TB, szocho; ÁFA a könyvelő levele szerint"
        private const val SWAP_2026 = "10/2025. (IV. 30.) NGM rendelet (RSM, BDO összefoglalók)"
        private const val MT_102 = "Mt. 102. § (Dec 24 munkaszüneti nap 2027-től, Országgyűlés 2026-11-03)"
        private const val ART_ANNUAL_VAT =
            "Art. 2. melléklet I. B) 3.1.3, hatályos szöveg a Jogtárban (olvasva 2026-12-27), " +
                "https://net.jogtar.hu/jogszabaly?docid=a1700150.tv"

        // Áfa tv. 192. § (2) sends a 191. § (1) c) exit to the Adóig. vhr. change-notification rules; the
        // 15 days is the general Art. 44. § deadline. The Adóig. vhr. text itself was not read.
        private const val AAM_EXIT_NOTICE =
            "Áfa tv. 192. § (2) + Art. 44. § (változásbejelentés 15 napon belül), Jogtár 2026-12-27; " +
                "az Adóig. vhr. szövegét nem olvastuk"
        private const val CHAMBER_2026 =
            "Billingo tudástár (2026-10-02): 5 000 Ft, március 31., " +
                "induló vállalkozásnál a regisztrációt követő 5 munkanap (másodlagos forrás)"
        private const val CHAMBER_2027 =
            "2026. évi LXXXIII. tv. (hatályos 2027-01-01) a kötelező kamarai hozzájárulást megszünteti; " +
                "FATÁJ 2026-12, másodlagos források, a törvényszöveget nem olvastuk"

        private const val DEADLINES =
            "Art. 2. melléklet I. B) 1.1 és 2.1–2.2; Art. 3. melléklet I. 1.1.3, 1.2.4, 2.1 és 4.1.3; Art. 50. § (1a); " +
                "Htv. 39/A. § (7) és (9); Jogtár 2026-12-27. A szocho napja: NAV-naptár (Adóvilág 2027. január)"

        private const val STORNO_2026 =
            "Áfa tv. 153/C. § (1) a), Jogtár (hatály 2026.XII.1.–XII.31., olvasva 2026-12-26), " +
                "https://net.jogtar.hu/jogszabaly?docid=a0700127.tv; 2665 kitöltési útmutató (2026), 31. sor, 64–66. sor; " +
                "research_notes/storno-modositas.md"
        private const val STORNO_2027 =
            "A 2026-os szabály: az Áfa tv. 2027.I.1-jei állapotát és a 2765 nyomtatványt nem olvastuk; " +
                "research_notes/storno-modositas.md"

        private val deadlines =
            Sourced.confirmed(
                FilingDeadlines(
                    periodicVatDayOfMonth = 20,
                    annualVat = MonthDay.of(2, 25),
                    contributionsDayOfMonth = 12,
                    annualIncomeTax = MonthDay.of(5, 20),
                    localBusinessTax = MonthDay.of(5, 31),
                ),
                DEADLINES,
            )

        // Rows 05–07, 64–66 and 12–14 of the 2665 (and of the 2765 draft, whose core rows keep their numbers).
        // 12–14: NAV eÁFA tax codes MP12–MP14 "Közösségen belülről történő 5/18/27%-os kulcs alá tartozó
        // termékbeszerzés"; an MPnn code is main row nn (NAV eVAT, docs/standard_adokod/Readme.md); spec 2.4
        // codes a 27% car acquisition "MP14 MD69".
        private val vatRates =
            Sourced.confirmed(
                VatRates(
                    general = BigDecimal("0.27"),
                    rates =
                        listOf(
                            VatRate(BigDecimal("0.05"), saleRow = "05", purchaseRow = "64", acquisitionRow = "12"),
                            VatRate(BigDecimal("0.18"), saleRow = "06", purchaseRow = "65", acquisitionRow = "13"),
                            VatRate(BigDecimal("0.27"), saleRow = "07", purchaseRow = "66", acquisitionRow = "14"),
                        ),
                ),
                "Áfa tv. 82. § (1)–(2), 3. és 3/A. melléklet",
            )

        private val annualVatLimits = Sourced.confirmed(VatAnnualFilingLimits(Forint.of(250_000), Forint.of(50_000_000)), ART_ANNUAL_VAT)
        private val aamExitNoticeDays = Sourced.provisional(15, AAM_EXIT_NOTICE)

        private val baseHolidays =
            setOf(
                MonthDay.of(1, 1),
                MonthDay.of(3, 15),
                MonthDay.of(5, 1),
                MonthDay.of(8, 20),
                MonthDay.of(10, 23),
                MonthDay.of(11, 1),
                MonthDay.of(12, 25),
                MonthDay.of(12, 26),
            )

        private val hipaBands =
            Sourced.confirmed(
                listOf(
                    HipaBand(Forint.of(12_000_000), Forint.of(2_500_000)),
                    HipaBand(Forint.of(18_000_000), Forint.of(6_000_000)),
                    HipaBand(Forint.of(25_000_000), Forint.of(8_500_000)),
                ),
                HTV_39A,
            )

        private val accounts =
            Sourced.confirmed(
                NavAccounts(
                    personalIncomeTax = "10032000-06056353",
                    socialSecurityContribution = "10032000-06055802",
                    socialContributionTax = "10032000-06055912",
                    vat = "10032000-01076868",
                ),
                ACCOUNTS,
            )

        private val rules2026 =
            TaxYearRules(
                year = 2026,
                minimumWage = Sourced.confirmed(Forint.of(322_800), NAV_100),
                guaranteedMinimumWage = Sourced.confirmed(Forint.of(373_200), NAV_100),
                costRatios = Sourced.confirmed(listOf(BigDecimal("0.45"), BigDecimal("0.80"), BigDecimal("0.90")), SZJA_TV),
                personalIncomeTaxRate = Sourced.confirmed(BigDecimal("0.15"), NAV_100),
                socialSecurityContributionRate = Sourced.confirmed(BigDecimal("0.185"), NAV_03),
                socialContributionTaxRate = Sourced.confirmed(BigDecimal("0.13"), NAV_03),
                vatRates = vatRates,
                vatSmallBusinessExemptionThreshold = Sourced.confirmed(Forint.of(20_000_000), AFA_TV_188),
                vatMonthlyFilingThreshold = Sourced.confirmed(Forint.of(1_000_000), ART_2_MELL),
                vatAnnualFilingLimits = annualVatLimits,
                vatExemptionExitNoticeDays = aamExitNoticeDays,
                hipaBands = hipaBands,
                deadlines = deadlines,
                chamberFee = Sourced.provisional(ChamberFee(Forint.of(5_000), LocalDate.of(2026, 3, 31), 5), CHAMBER_2026),
                forms = Sourced.confirmed(FormCodes("2665", "26A60", "2658", "26SZJA", "26HIPAK"), "NAV nyomtatványok 2026"),
                anykTemplates =
                    mapOf(
                        "2665" to
                            Sourced.confirmed(
                                AnykTemplate(
                                    "2665",
                                    "NAV_2665_2_0.tem.enyk",
                                    "2.0",
                                    LocalDate.of(2026, 8, 26),
                                    "2665_mezoazonositok.xlsx (NAV, 2026.01.01)",
                                ),
                                "NAV ÁNYK nyomtatványkitöltő programok: 2665, v2.0 (2026.08.26)",
                            ),
                    ),
                navAccounts = accounts,
                purchaseStornoCorrection = Sourced.confirmed(PurchaseStornoCorrection("31", 15), STORNO_2026),
                workCalendar =
                    WorkCalendarYear(
                        year = 2026,
                        fixedHolidays = Sourced.confirmed(baseHolidays, "Mt. 102. §"),
                        extraRestDays =
                            Sourced.confirmed(
                                setOf(LocalDate.of(2026, 1, 2), LocalDate.of(2026, 8, 21), LocalDate.of(2026, 12, 24)),
                                SWAP_2026,
                            ),
                        workingSaturdays =
                            Sourced.confirmed(
                                setOf(LocalDate.of(2026, 1, 10), LocalDate.of(2026, 8, 8), LocalDate.of(2026, 12, 12)),
                                SWAP_2026,
                            ),
                    ),
            )

        private val rules2027 =
            TaxYearRules(
                year = 2027,
                minimumWage = Sourced.provisional(Forint.of(347_000), MIN_WAGE_2027),
                guaranteedMinimumWage = Sourced.provisional(Forint.of(396_000), MIN_WAGE_2027),
                costRatios = Sourced.confirmed(listOf(BigDecimal("0.45"), BigDecimal("0.80"), BigDecimal("0.90")), "$SZJA_TV; $LXXX_2026"),
                personalIncomeTaxRate = Sourced.confirmed(BigDecimal("0.15"), NAV_100),
                socialSecurityContributionRate = Sourced.confirmed(BigDecimal("0.185"), NAV_03),
                socialContributionTaxRate = Sourced.confirmed(BigDecimal("0.13"), NAV_03),
                vatRates = vatRates,
                vatSmallBusinessExemptionThreshold = Sourced.confirmed(Forint.of(22_000_000), "$AFA_TV_188 (2027.I.1-től)"),
                vatMonthlyFilingThreshold = Sourced.confirmed(Forint.of(1_000_000), ART_2_MELL),
                vatAnnualFilingLimits = annualVatLimits,
                vatExemptionExitNoticeDays = aamExitNoticeDays,
                hipaBands = hipaBands,
                deadlines = deadlines,
                chamberFee = Sourced.provisional(null, CHAMBER_2027),
                forms = Sourced.provisional(FormCodes("2765", "27A60", "2758", "27SZJA", "27HIPAK"), "elnevezési konvenció alapján"),
                // Only a draft of 2765 is published (NAV, 2026.12.02), with the right to change it.
                anykTemplates = emptyMap(),
                navAccounts = accounts,
                purchaseStornoCorrection = Sourced.provisional(PurchaseStornoCorrection("31", 15), STORNO_2027),
                workCalendar =
                    WorkCalendarYear(
                        year = 2027,
                        fixedHolidays = Sourced.confirmed(baseHolidays + MonthDay.of(12, 24), MT_102),
                        extraRestDays =
                            Sourced.provisional(
                                emptySet(),
                                "2027-es áthelyezési rendelet 2026-12-10-ig nem jelent meg (Portfolio)",
                            ),
                        workingSaturdays =
                            Sourced.provisional(
                                emptySet(),
                                "2027-es áthelyezési rendelet 2026-12-10-ig nem jelent meg (Portfolio)",
                            ),
                    ),
            )

        /** The built-in rule books. */
        val DEFAULT = RuleBook(mapOf(2026 to rules2026, 2027 to rules2027))
    }
}
