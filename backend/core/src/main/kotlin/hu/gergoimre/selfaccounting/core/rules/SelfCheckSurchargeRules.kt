package hu.gergoimre.selfaccounting.core.rules

import hu.gergoimre.selfaccounting.core.money.Forint
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/**
 * The self-check surcharge rule the app files with, every value checked against the statute text in
 * force for 2026 and 2027 (Art. 209., 211. and 212. §, read 2026-12-30) and confirmed by the owner on
 * 2026-12-30. Which days count is not in the statute: it follows NAV's form guide and calculator, so it
 * stays provisional and a result built on it says so.
 */
internal object SelfCheckSurchargeRules {
    private const val ART = "https://net.jogtar.hu/jogszabaly?docid=a1700150.tv"
    private const val ART_212_1 =
        "Art. 212. § (1): „…minden naptári nap után a késedelem, illetve az esedékesség előtti igénybevétel " +
            "(felszámítás) időpontjában érvényes jegybanki alapkamat háromszázhatvanötöd része.” $ART"
    private const val ART_212_1B_209_2 =
        "Art. 212. § (1b) → 209. § (2): „A késedelmi pótlék napi mértékét három tizedesjegy pontossággal, " +
            "a további tizedeseket elhagyva kell megállapítani.” $ART"
    private const val ART_212_1A =
        "Art. 212. § (1a): „Ugyanazon bevallás ismételt önellenőrzése esetén az önellenőrzési pótlék mértéke " +
            "az (1) bekezdésben foglaltak szerint számított összeg másfélszerese.” $ART"
    private const val ART_211_3C =
        "Art. 211. § (3) c): az Áfa tv. 184. § (2) c) szerinti (eÁFA) bevallás önellenőrzése „a bevallás " +
            "benyújtásától, de legkésőbb az esedékességétől számított tizenöt napon belül”; " +
            "https://njt.hu/jogszabaly/2017-150-00-00"
    private const val ROUNDING =
        "NAV 2665 kitöltési útmutató: „Az adót, önellenőrzési pótlékot ezer forintra kerekítve kell megfizetni.” " +
            "(499 Ft-ig lefelé, 500 Ft-tól felfelé); Art. 2. melléklet I. A) 1.; Art. 212. § (2) 5 000 Ft-os " +
            "korlátja csak pótlólagos adófizetés nélküli önellenőrzésre vonatkozik. $ART"
    private const val DAY_COUNT =
        "NAV 2678 kitöltési útmutató (2026-12-08): „az eredeti bevallási határidőt követő naptól az " +
            "önellenőrzés benyújtásáig minden naptári napra”; NAV önellenőrzésipótlék-kalkulátor: „Vége dátum: " +
            "az önellenőrzési nyomtatvány benyújtásának napja”. A törvény nem mondja ki."
    private const val MNB =
        "MNB jegybanki alapkamat táblázat, https://www.mnb.hu/Jegybanki_alapkamat_alakulasa; " +
            "2026-12-15-i monetáris tanácsülés: változatlan 5,50%"

    val RULE =
        SelfCheckSurchargeRule(
            baseRates =
                Sourced.confirmed(
                    BaseRates(
                        listOf(
                            BaseRateSegment(LocalDate.of(2024, 9, 25), BigDecimal("0.0650")),
                            BaseRateSegment(LocalDate.of(2026, 2, 25), BigDecimal("0.0625")),
                            BaseRateSegment(LocalDate.of(2026, 6, 24), BigDecimal("0.0600")),
                            BaseRateSegment(LocalDate.of(2026, 7, 22), BigDecimal("0.0575")),
                            BaseRateSegment(LocalDate.of(2026, 8, 26), BigDecimal("0.0550")),
                        ),
                        knownUntil = LocalDate.of(2026, 12, 30),
                    ),
                    MNB,
                ),
            dailyRate =
                Sourced.confirmed(
                    DailyRateRule(multiplier = BigDecimal.ONE, addition = BigDecimal.ZERO, yearDays = 365, percentDecimals = 3),
                    "$ART_212_1; $ART_212_1B_209_2",
                ),
            dayCount = Sourced.provisional(DayCountRule(startsDayAfterDue = true, includesSelfCheckDay = true), DAY_COUNT),
            repeatMultiplier = Sourced.confirmed(BigDecimal("1.5"), ART_212_1A),
            limits = Sourced.confirmed(SurchargeLimits(Forint.of(1_000), RoundingMode.HALF_UP, cap = null), ROUNDING),
            exemptions = Sourced.confirmed(setOf(SurchargeExemption.EAFA_WITHIN_15_DAYS), ART_211_3C),
        )
}
