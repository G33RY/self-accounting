package hu.gergoimre.selfaccounting.app.bank.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.bank.api.BankAccount
import hu.gergoimre.selfaccounting.app.bank.api.BankAccountId
import hu.gergoimre.selfaccounting.app.bank.api.BankAccounts
import hu.gergoimre.selfaccounting.app.bank.api.BankAuthorities
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionPatch
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.bank.api.CreditPayment
import hu.gergoimre.selfaccounting.app.bank.api.CreditPayments
import hu.gergoimre.selfaccounting.app.bank.api.StoredBankTransaction
import hu.gergoimre.selfaccounting.app.bank.internal.BankImport
import hu.gergoimre.selfaccounting.app.bank.internal.BankImportService
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/v1")
class BankController(
    private val accounts: BankAccounts,
    private val imports: BankImportService,
    private val transactions: BankTransactionService,
    private val creditPayments: CreditPayments,
) {
    @HasAuthority(BankAuthorities.READ)
    @GetMapping("/bank-accounts")
    fun accounts(): List<BankAccount> = accounts.list()

    @RequiresIdempotencyKey
    @HasAuthority(BankAuthorities.IMPORT)
    @PostMapping("/bank-imports", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun import(
        @RequestPart("file") file: MultipartFile,
        @RequestParam accountId: UUID,
    ): BankImport = imports.import(BankAccountId(accountId), file.originalFilename, file.bytes, Actor.current())

    @HasAuthority(BankAuthorities.READ)
    @GetMapping("/bank-imports")
    fun imports(
        @RequestParam(required = false) accountId: UUID?,
    ): List<BankImport> = imports.list(accountId?.let(::BankAccountId))

    @HasAuthority(BankAuthorities.READ)
    @GetMapping("/bank-transactions")
    fun transactions(
        @RequestParam(required = false) accountId: UUID?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @RequestParam(required = false) status: ClassificationStatus?,
        @RequestParam(required = false) partnerId: UUID?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "${Pages.DEFAULT_SIZE}") size: Int,
    ): PageResponse<StoredBankTransaction> =
        transactions.page(accountId?.let(::BankAccountId), from, to, status, partnerId?.let(::PartnerId), cursor, size)

    /** Whether a credit pays a sale, e.g. right after the owner answered that it is revenue. */
    @HasAuthority(BankAuthorities.READ)
    @GetMapping("/bank-transactions/{id}/paid-invoices")
    fun paidInvoices(
        @PathVariable id: UUID,
    ): CreditPayment = creditPayments.of(BankTransactionId(id))

    @HasAuthority(BankAuthorities.WRITE)
    @PatchMapping("/bank-transactions/{id}")
    fun patch(
        @PathVariable id: UUID,
        @RequestBody patch: BankTransactionPatch,
        ifMatch: IfMatch,
    ): ResponseEntity<StoredBankTransaction> =
        transactions.patch(BankTransactionId(id), patch, Actor.current(), ifMatch).let { versioned(it, it.version) }
}
