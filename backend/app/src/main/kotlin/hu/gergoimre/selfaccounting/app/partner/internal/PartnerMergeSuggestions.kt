package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.inbox.api.Question
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionStatus
import hu.gergoimre.selfaccounting.app.partner.api.MergeSuggestion
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerRef
import hu.gergoimre.selfaccounting.app.partner.api.PartnerReferences
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component
import java.util.UUID

/** One answer to a "same partner?" question: merge [absorbed] into [survivor], or keep the two apart. */
sealed interface MergeAnswer {
    data class Merge(
        val survivor: PartnerId,
        val absorbed: PartnerId,
    ) : MergeAnswer

    data class KeepSeparate(
        val a: PartnerId,
        val b: PartnerId,
    ) : MergeAnswer

    companion object {
        private const val MERGE = "MERGE"
        private const val KEEP = "KEEP"

        fun merge(
            survivor: PartnerId,
            absorbed: PartnerId,
        ) = "$MERGE:$survivor:$absorbed"

        fun keep(
            a: PartnerId,
            b: PartnerId,
        ) = "$KEEP:$a:$b"

        /** The answer an option value stands for; null for a value of no such question. */
        fun parse(value: String): MergeAnswer? {
            val parts = value.split(':')
            if (parts.size != PARTS) return null
            val first = PartnerId(UUID.fromString(parts[1]))
            val second = PartnerId(UUID.fromString(parts[2]))
            return when (parts[0]) {
                MERGE -> Merge(first, second)
                KEEP -> KeepSeparate(first, second)
                else -> null
            }
        }

        private const val PARTS = 3
    }
}

/**
 * Asks the owner once whether two partners are the same one (design §4.6): never merged
 * automatically, since a merge moves decisions and deciding is the owner's. "Keep separate" is
 * remembered, so the question is not asked again.
 */
@Component
class PartnerMergeSuggestions(
    private val repo: PartnerRepository,
    private val mergeRepo: PartnerMergeRepository,
    private val identifierRepo: PartnerIdentifierRepository,
    private val questions: QuestionService,
    private val references: List<PartnerReferences>,
) {
    fun suggest(
        a: PartnerId,
        b: PartnerId,
    ) {
        if (a == b || mergeRepo.refused(a, b)) return
        val (first, second) = listOf(a, b).sortedBy { it.value }
        val rows = repo.findAll(listOf(first, second)).associateBy { it.id }
        val one = rows[first] ?: return
        val other = rows[second] ?: return
        if (one.mergedInto != null || other.mergedInto != null) return
        questions.ask(
            kind = QuestionKind.PARTNER_MERGE,
            text = Catalog.text("question.PARTNER_MERGE", "first" to one.displayName, "second" to other.displayName),
            details = listOf(detail(one), detail(other)),
            options =
                listOf(
                    QuestionOption(MergeAnswer.merge(first, second), "option.PARTNER_MERGE.into", "partner" to one.displayName),
                    QuestionOption(MergeAnswer.merge(second, first), "option.PARTNER_MERGE.into", "partner" to other.displayName),
                    QuestionOption(MergeAnswer.keep(first, second), "option.PARTNER_MERGE.keepSeparate"),
                ),
            dedupeKey = dedupeKey(first, second),
            subjectType = SUBJECT,
            subjectId = first,
        )
    }

    /** The open questions naming [partner], each with the other partner. */
    fun openFor(partner: PartnerId): List<Pair<Question, PartnerId>> =
        open().mapNotNull { (q, pair) ->
            when (partner) {
                pair.a -> q to pair.b
                pair.b -> q to pair.a
                else -> null
            }
        }

    /** The partner [row] was merged into (followed to the end), and its open suggestions as the partner page shows them. */
    fun shownFor(row: PartnerRow): Pair<PartnerId?, List<MergeSuggestion>> {
        val open = openFor(row.id)
        val others = repo.findAll(open.map { it.second }).associateBy { it.id }
        val suggestions =
            open.mapNotNull { (q, other) ->
                others[other]?.let { MergeSuggestion(q.id, PartnerRef(it.id, it.displayName, it.kind)) }
            }
        return row.mergedInto?.let { mergeRepo.canonical(it) } to suggestions
    }

    /** How many open questions name each partner. */
    fun openCounts(): Map<PartnerId, Int> =
        open()
            .flatMap { (_, pair) -> listOf(pair.a, pair.b) }
            .groupingBy { it }
            .eachCount()

    private fun open(): List<Pair<Question, MergeAnswer.KeepSeparate>> =
        questions
            .list(QuestionStatus.OPEN)
            .filter { it.kind == QuestionKind.PARTNER_MERGE }
            .mapNotNull { q ->
                q.options.firstNotNullOfOrNull { MergeAnswer.parse(it.value) as? MergeAnswer.KeepSeparate }?.let { q to it }
            }

    /**
     * Answers the open question about the pair with the merge the owner made on the partner page, so
     * it is not left waiting; its answer then finds the merge done.
     */
    fun answerWithMerge(
        survivor: PartnerId,
        absorbed: PartnerId,
        actor: String,
    ) {
        val open = openFor(survivor).firstOrNull { it.second == absorbed }?.first ?: return
        questions.answer(open.id, MergeAnswer.merge(survivor, absorbed), VIA_PARTNER_PAGE, actor)
    }

    private fun detail(row: PartnerRow) =
        Catalog.text(
            "question.PARTNER_MERGE.partner",
            "partner" to row.displayName,
            "identifiers" to
                identifierRepo
                    .identifiers(listOf(row.id))
                    .filter { it.identifier.kind.strong }
                    .joinToString { it.identifier.value }
                    .ifEmpty { "–" },
            "count" to references.sumOf { it.count(row.id) },
        )

    private fun dedupeKey(
        first: PartnerId,
        second: PartnerId,
    ) = "partner-merge:$first:$second"

    companion object {
        const val SUBJECT = "partner"
        const val VIA_PARTNER_PAGE = "WEB"
    }
}
