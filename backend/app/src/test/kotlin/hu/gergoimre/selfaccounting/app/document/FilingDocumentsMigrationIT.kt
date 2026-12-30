package hu.gergoimre.selfaccounting.app.document

import hu.gergoimre.selfaccounting.app.IntegrationTest
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.jdbc.datasource.init.ScriptUtils
import java.util.UUID

/**
 * Filing documents stored before they had their own status (as LINKED, the invoices' status): a
 * by-hand receipt, an accountant's return, and eÁFA's sent XML and NAV receipt. V202612301700
 * reclassifies them, and only those the filing tables point to.
 */
class FilingDocumentsMigrationIT : IntegrationTest() {
    private fun document(status: String): UUID {
        val id = UUID.randomUUID()
        jdbc
            .sql(
                "insert into document (id, sha256, source, mime_type, size_bytes, storage_key, status, received_at, " +
                    "created_at, updated_at) values (:id, :sha, 'UPLOAD', 'application/pdf', 1, :key, :status, now(), now(), now())",
            ).param("id", id)
            .param("sha", id.toString().replace("-", "").padEnd(64, '0'))
            .param("key", "doc-$id")
            .param("status", status)
            .update()
        return id
    }

    private fun statusOf(id: UUID): String =
        jdbc
            .sql("select status from document where id = :id")
            .param("id", id)
            .query(String::class.java)
            .single()

    @Test
    fun `the documents the filing tables point to and stored as LINKED become filing documents, and nothing else changes`() {
        val receipt = document("LINKED")
        val accountantReturn = document("LINKED")
        val invoiceDocument = document("LINKED")
        val waiting = document("RECEIVED")
        val sentXml = document("LINKED")
        val navReceipt = document("LINKED")
        val filing = UUID.randomUUID()
        jdbc
            .sql(
                "insert into filing (id, kind, period_start, period_end, version, state, required, result, inputs_hash, result_hash, " +
                    "receipt_document_id, created_at, updated_at) values (:id, 'VAT_RETURN', '2026-10-01', '2026-10-31', 1, 'SUBMITTED', " +
                    "true, '{}', :hash, :hash, :receipt, now(), now())",
            ).param("id", filing)
            .param("hash", "0".repeat(64))
            .param("receipt", receipt)
            .update()
        jdbc
            .sql(
                "insert into filing_accountant_figures (id, kind, period_start, period_end, verification, document_id, recorded_by, " +
                    "recorded_at, created_at, updated_at, version) values (:id, 'VAT_RETURN', '2026-09-01', '2026-09-30', " +
                    "'AI_UNVERIFIED', :document, 'owner', now(), now(), now(), 1)",
            ).param("id", UUID.randomUUID())
            .param("document", accountantReturn)
            .update()

        jdbc
            .sql(
                "insert into eafa_submission (id, filing_id, declaration_schema, method, state, xml_document_id, bevfeld_document_id, " +
                    "created_at, updated_at) values (:id, :filing, 'VAT_DECLARATION', 'BASE', 'SUBMITTED', :xml, :receipt, now(), now())",
            ).param("id", UUID.randomUUID())
            .param("filing", filing)
            .param("xml", sentXml)
            .param("receipt", navReceipt)
            .update()

        DriverManagerDataSource(postgres.jdbcUrl, "app_owner", OWNER_PASSWORD).connection.use {
            ScriptUtils.executeSqlScript(it, ClassPathResource("db/migration/V202612301700__filing_documents.sql"))
        }

        statusOf(receipt) shouldBe "FILING"
        statusOf(accountantReturn) shouldBe "FILING"
        statusOf(sentXml) shouldBe "FILING"
        statusOf(navReceipt) shouldBe "FILING"
        statusOf(invoiceDocument) shouldBe "LINKED"
        statusOf(waiting) shouldBe "RECEIVED"
    }
}
