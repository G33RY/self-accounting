package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.core.classify.BankTransactionClassifier
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import org.springframework.stereotype.Component

/** Core's bank classifier with the rule book and the owner's accounts as the bank names them on transfers. */
@Component
class BankClassifiers(
    private val accounts: BankAccountRepository,
    private val ruleBook: RuleBook,
    private val props: AppProperties,
) {
    fun classifier() =
        BankTransactionClassifier(
            ruleBook,
            (accounts.names() + props.ownAccountNames).filter { it.isNotBlank() }.toSet(),
        )
}
