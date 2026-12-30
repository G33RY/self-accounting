package hu.gergoimre.selfaccounting.app.platform.common

/** The Hungarian adószám, 12345678-1-42: the törzsszám, the VAT code and the county code. */
object HuTaxNumberFormat {
    /** The digits of the törzsszám, which names the taxpayer. */
    const val TORZSSZAM_DIGITS = 8

    /** The digits of the whole adószám. */
    const val DIGITS = 11
}
