package hu.gergoimre.selfaccounting.nav.common

import hu.gergoimre.selfaccounting.nav.Samples
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class NavCryptoTest {
    @Test
    fun `manageInvoice signature matches the worked example in the Online Számla spec v3_0 section 1_5_1`() {
        val first = NavCrypto.operationHash("CREATE", "QWJjZDEyMzQ=")
        val second = NavCrypto.operationHash("MODIFY", "RGNiYTQzMjE=")

        first shouldBe
            "4317798460962869BC67F07C48EA7E4A3AFA301513CEB87B8EB94ECF92BC220A" +
            "89C480F87F0860E85E29A3B6C0463D4F29712C5AD48104A6486CE839DC2F24CB"
        second shouldBe
            "A881218238933F6FFB9E167445CB4DAA9749BCF484FDE48AB7649FD25E8B634A" +
            "4736A65A7C4A8E2831119F739837E006566F97370415AAD55E268605206F2A6C"
        NavCrypto.requestSignature(
            requestId = "TSTKFT1222564",
            timestamp = Instant.parse("2017-12-30T18:25:45.000Z"),
            signKey = "ce-8f5e-215119fa7dd621DLMRHRLH2S",
            operationHashes = listOf(first, second),
        ) shouldBe
            "60BC80609EE3B8F42FE904200A49A1921A1DADA08D55319ACD40C59F626514B7" +
            "4EEA49011D372600A10DBCF8199D590DA9C2841D987308F2D83DAE17C2470C42"
    }

    /**
     * NAV API Gateway interface specification v0.3, §2.4.1 (eÁFA `manageDeclarationPartition`): the
     * partial authentication is requestId + UTC timestamp + signing key + the uppercase SHA3-512 of the
     * octet-stream part. The inputs and the expected signature are the spec's own worked example. The
     * PDF wraps the key across a line, dropping its second hyphen; only the hyphenated key (the same
     * key as in the Online Számla example above) reproduces the expected value.
     */
    @Test
    fun `multipart partition signature matches the worked example in the API Gateway spec section 2_4_1`() {
        NavCrypto.requestSignature(
            requestId = "TSTKFT1222564",
            timestamp = Instant.parse("2017-12-30T18:25:45.000Z"),
            signKey = "ce-8f5e-215119fa7dd621DLMRHRLH2S",
            operationHashes =
                listOf(
                    "797EB337CB3FD673976F67DE36230DFEEB3A7BC62F68423DEB3607BB211EED7E" +
                        "57E8515A5B8C865B97799E16961EE83FE13D5A82A4951ADF4BB42C779832883B",
                ),
        ) shouldBe
            "BBC670463D11CFE8428F492807CA9086243B13015DA41605E077830EC37459543" +
            "DE1C0965C2BD1A9D8811FAFAED0D465107A93D8EA0E9BBC2ECB8DCA18FB2F17"
    }

    @Test
    fun `query signature matches NAV's queryInvoiceData API sample`() {
        val sample = Samples.text("api-queryInvoiceData.xml")

        NavCrypto.requestSignature(
            requestId = Samples.tag(sample, "common:requestId"),
            timestamp = Instant.parse(Samples.tag(sample, "common:timestamp")),
            signKey = Samples.comment(sample, "signKey"),
        ) shouldBe Samples.tag(sample, "common:requestSignature")
    }

    @Test
    fun `index hashes and signature match NAV's three-invoice manageInvoice API sample`() {
        val sample = Samples.text("api-manageInvoice.xml")
        val operations =
            Regex("<invoiceOperation>([A-Z]+)</invoiceOperation>\\s*<invoiceData>([^<]+)</invoiceData>")
                .findAll(sample)
                .map { it.groupValues[1] to it.groupValues[2].trim() }
                .toList()
        val hashes = operations.map { (operation, data) -> NavCrypto.operationHash(operation, data) }

        hashes shouldBe listOf("firstIndexHash", "secondIndexHash", "thirdIndexHash").map { Samples.comment(sample, it) }
        NavCrypto.requestSignature(
            requestId = Samples.tag(sample, "common:requestId"),
            timestamp = Instant.parse(Samples.tag(sample, "common:timestamp")),
            signKey = Samples.comment(sample, "signKey"),
            operationHashes = hashes,
        ) shouldBe Samples.tag(sample, "common:requestSignature")
    }

    @Test
    fun `password hash is uppercase SHA-512`() {
        // SHA-512("password"), a published test vector.
        NavCrypto.passwordHash("password") shouldBe
            "B109F3BBBC244EB82441917ED06D618B9008DD09B3BEFD1B5E07394C706A8BB9" +
            "80B1D7785E5976EC049B46DF5F1326AF5A2EA6D103FD07C95385FFAB0CACBC86"
    }

    @Test
    fun `exchange token is decrypted with AES-128-ECB using the exchange key`() {
        val exchangeKey = "0123456789ABCDEF"
        val token = "b1aca173-d9e8-4561-9237-0511eed99eaa2P0ZHLXBRI2U"
        val cipher =
            Cipher
                .getInstance(
                    "AES/ECB/PKCS5Padding",
                ).apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(exchangeKey.toByteArray(), "AES")) }
        val encoded = Base64.getEncoder().encodeToString(cipher.doFinal(token.toByteArray()))

        NavCrypto.decryptExchangeToken(Base64.getDecoder().decode(encoded), exchangeKey) shouldBe token
    }
}
