package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.invoice.api.CashPayment
import hu.gergoimre.selfaccounting.app.invoice.api.CashPaymentId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.InvoiceCashPaymentRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE_CASH_PAYMENT
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock

/** The owner's cash payments of sales invoices (`invoice_cash_payment`). */
@Repository
class CashPaymentRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun insert(
        payment: CashPayment,
        actor: String,
    ) {
        dsl
            .insertInto(INVOICE_CASH_PAYMENT)
            .set(INVOICE_CASH_PAYMENT.ID, payment.id.value)
            .set(INVOICE_CASH_PAYMENT.INVOICE_ID, payment.invoiceId.value)
            .set(INVOICE_CASH_PAYMENT.PAID_ON, payment.date)
            .set(INVOICE_CASH_PAYMENT.AMOUNT, payment.amount.amount)
            .set(INVOICE_CASH_PAYMENT.CURRENCY, payment.amount.currency.code)
            .set(INVOICE_CASH_PAYMENT.RECORDED_BY, actor)
            .set(INVOICE_CASH_PAYMENT.CREATED_AT, clock.instant().utc())
            .execute()
    }

    /** True when the payment of [invoice] was there and is now gone. */
    fun delete(
        invoice: InvoiceId,
        id: CashPaymentId,
    ): Boolean =
        dsl
            .deleteFrom(INVOICE_CASH_PAYMENT)
            .where(INVOICE_CASH_PAYMENT.ID.eq(id.value).and(INVOICE_CASH_PAYMENT.INVOICE_ID.eq(invoice.value)))
            .execute() == 1

    fun of(invoice: InvoiceId): List<CashPayment> =
        dsl
            .selectFrom(INVOICE_CASH_PAYMENT)
            .where(INVOICE_CASH_PAYMENT.INVOICE_ID.eq(invoice.value))
            .orderBy(INVOICE_CASH_PAYMENT.PAID_ON, INVOICE_CASH_PAYMENT.ID)
            .fetch(::payment)

    fun all(): List<CashPayment> =
        dsl
            .selectFrom(INVOICE_CASH_PAYMENT)
            .orderBy(INVOICE_CASH_PAYMENT.PAID_ON, INVOICE_CASH_PAYMENT.ID)
            .fetch(::payment)

    private fun payment(r: InvoiceCashPaymentRecord) =
        CashPayment(
            id = CashPaymentId(checkNotNull(r.id) { "id is null" }),
            invoiceId = InvoiceId(checkNotNull(r.invoiceId) { "invoice_id is null" }),
            date = checkNotNull(r.paidOn) { "paid_on is null" },
            amount =
                Money(
                    checkNotNull(r.amount) { "amount is null" },
                    CurrencyCode.of(checkNotNull(r.currency) { "currency is null" }.trim()),
                ),
            recordedBy = checkNotNull(r.recordedBy) { "recorded_by is null" },
        )
}
