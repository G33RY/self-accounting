package hu.gergoimre.selfaccounting.app.filing

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.conditions.ArchPredicates.are
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods
import hu.gergoimre.selfaccounting.app.filing.api.EafaSubmitCommands
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaConnection
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaPreparationAccess
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaSubmissionAccess
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.RoguePreparation
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.RogueSubmittingJob
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.RogueSubmittingListener
import hu.gergoimre.selfaccounting.app.filing.internal.eafaconnection.RogueConnectionCheck
import hu.gergoimre.selfaccounting.app.filing.web.NavSubmissionController
import hu.gergoimre.selfaccounting.app.platform.jobs.ScheduledJob
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramNavButtons
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSchema
import hu.gergoimre.selfaccounting.nav.eafa.EafaClient
import hu.gergoimre.selfaccounting.nav.eafa.EafaSubmissionClient
import hu.gergoimre.selfaccounting.nav.eafa.SubmitCommand
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.CommandLineRunner
import org.springframework.context.event.EventListener
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.transaction.event.TransactionalEventListener

/**
 * "it must never submit by itself" (acceptance check 2): only [EafaSubmitCommands] files a return with
 * NAV, only the owner's web and Telegram entry points reach it, and no job, listener or runner does.
 * Each rule is also run on a deliberately broken class, so a rule that stopped biting fails here.
 */
class EafaArchitectureTest {
    @Test
    fun `the production classes keep every rule`() {
        val production = ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages(ROOT)
        RULES.forEach { it.check(production) }
    }

    @Test
    fun `a job that submits by itself breaks the rules`() {
        val withRogue =
            ClassFileImporter().importClasses(
                RogueSubmittingJob::class.java,
                EafaSubmissionClient::class.java,
                SubmitCommand::class.java,
            )

        violations(ONLY_COMMANDS_SUBMIT, withRogue) shouldContain "RogueSubmittingJob"
    }

    @Test
    fun `a listener that reaches the submit command breaks the rules`() {
        val withRogue =
            ClassFileImporter().importClasses(RogueSubmittingListener::class.java, EafaSubmitCommands::class.java)

        violations(ONLY_OWNER_ENTRY_POINTS_REACH_COMMANDS, withRogue) shouldContain "RogueSubmittingListener"
    }

    @Test
    fun `a preparing class that holds the submitting client breaks the rules`() {
        val withRogue = ClassFileImporter().importClasses(RoguePreparation::class.java, EafaSubmissionAccess::class.java)

        violations(PREPARATION_CANNOT_SUBMIT, withRogue) shouldContain "RoguePreparation"
    }

    @Test
    fun `a connection check that holds a preparing or submitting client breaks the rules`() {
        val withRogue =
            ClassFileImporter().importClasses(RogueConnectionCheck::class.java, EafaPreparationAccess::class.java)

        violations(CONNECTION_CHECK_ONLY_READS, withRogue) shouldContain "RogueConnectionCheck"
    }

    @Test
    fun `a client with an operation that changes a return breaks the read-only client rule`() {
        val submitting = ClassFileImporter().importPackagesOf(EafaSubmissionClient::class.java)

        violations(cannotChangeReturns(EafaSubmissionClient::class.java), submitting) shouldContain "EafaSubmissionClient"
    }

    private fun violations(
        rule: ArchRule,
        classes: JavaClasses,
    ): String =
        rule
            .evaluate(classes)
            .failureReport
            .details
            .also { it.shouldNotBeEmpty() }
            .joinToString("\n")

    private companion object {
        const val ROOT = "hu.gergoimre.selfaccounting"
        val COMMANDS: String = EafaSubmitCommands::class.java.name
        val OWNER_ENTRY_POINTS = setOf(NavSubmissionController::class.java.name, TelegramNavButtons::class.java.name)

        /** Only the owner's command builds a [SubmitCommand] or calls `manageDeclarationSubmission`. */
        val ONLY_COMMANDS_SUBMIT: ArchRule =
            noClasses()
                .that()
                .doNotHaveFullyQualifiedName(COMMANDS)
                .and()
                .doNotHaveFullyQualifiedName(EafaSubmissionClient::class.java.name)
                .should()
                .callMethod(EafaSubmissionClient::class.java, "submit", SubmitCommand::class.java)
                .orShould()
                .callConstructor(SubmitCommand::class.java, String::class.java, DeclarationSchema::class.java)
                .because("only the owner's recorded command files a return with NAV")
                .allowEmptyShould(true)

        /**
         * Only the web controller and the Telegram handler of the owner's chat call the command. A button
         * press reaches the handler through the Telegram poller: that is the owner's command, not the app's.
         */
        val ONLY_OWNER_ENTRY_POINTS_REACH_COMMANDS: ArchRule =
            classes()
                .that()
                .haveFullyQualifiedName(COMMANDS)
                .should()
                .onlyHaveDependentClassesThat(
                    are(
                        DescribedPredicate.describe("the owner's web or Telegram entry point") { c: JavaClass ->
                            c.name in OWNER_ENTRY_POINTS || c.name == COMMANDS || c.name.startsWith("$COMMANDS$")
                        },
                    ),
                ).because("no job, listener or runner may reach the submit command")

        /** The two entry points are not themselves a job, listener or runner. */
        val ENTRY_POINTS_ARE_NOT_AUTOMATIC: ArchRule =
            noClasses()
                .that()
                .haveNameMatching(OWNER_ENTRY_POINTS.joinToString("|") { Regex.escape(it) })
                .should()
                .implement(ScheduledJob::class.java)
                .orShould()
                .implement(ApplicationRunner::class.java)
                .orShould()
                .implement(CommandLineRunner::class.java)

        val ENTRY_POINT_METHODS_ARE_NOT_TRIGGERED: ArchRule =
            noMethods()
                .that()
                .areDeclaredInClassesThat()
                .haveNameMatching(OWNER_ENTRY_POINTS.joinToString("|") { Regex.escape(it) })
                .should()
                .beMetaAnnotatedWith(Scheduled::class.java)
                .orShould()
                .beMetaAnnotatedWith(EventListener::class.java)
                .orShould()
                .beMetaAnnotatedWith(ApplicationModuleListener::class.java)
                .orShould()
                .beMetaAnnotatedWith(TransactionalEventListener::class.java)
                .orShould()
                .beAnnotatedWith(EventListener::class.java)
                .orShould()
                .beAnnotatedWith(ApplicationModuleListener::class.java)

        /** The preparing side (jobs, sweep, builder) never holds the client that can file. */
        val PREPARATION_CANNOT_SUBMIT: ArchRule =
            noClasses()
                .that()
                .resideInAnyPackage("..filing.internal..")
                .and()
                .doNotHaveFullyQualifiedName(EafaConnection::class.java.name)
                .and()
                .doNotHaveFullyQualifiedName(EafaSubmissionAccess::class.java.name)
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName(EafaSubmissionClient::class.java.name)
                .orShould()
                .dependOnClassesThat()
                .haveFullyQualifiedName(EafaSubmissionAccess::class.java.name)
                .because("prepare and status jobs depend only on EafaPreparationClient, which cannot submit")
                .allowEmptyShould(true)

        /**
         * "Test the eÁFA connection" (owner rule O9: never submits by itself): its package reaches NAV
         * only through the read-only [EafaClient], never anything that uploads, finalizes or submits.
         */
        val CONNECTION_CHECK_ONLY_READS: ArchRule =
            noClasses()
                .that()
                .resideInAPackage("..filing.internal.eafaconnection..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..filing.internal.eafa..", "..filing.api..", "..filing.web..")
                .orShould()
                .dependOnClassesThat()
                .haveFullyQualifiedName(EafaSubmissionClient::class.java.name)
                .orShould()
                .dependOnClassesThat()
                .haveFullyQualifiedName("hu.gergoimre.selfaccounting.nav.eafa.EafaPreparationClient")
                .orShould()
                .dependOnClassesThat()
                .haveFullyQualifiedName(SubmitCommand::class.java.name)
                .because("the connection test may only read; it has no way to upload, finalize or submit a return")

        /** [client] builds no `manage*` request (NAV's operations that change something): it cannot upload, finalize or submit. */
        fun cannotChangeReturns(client: Class<*>): ArchRule =
            noClasses()
                .that()
                .haveFullyQualifiedName(client.name)
                .should()
                .dependOnClassesThat()
                .haveNameMatching(".*\\.Manage\\w*Request")
                .because("EafaClient is the read-only half; only EafaSubmissionClient may change a return at NAV")

        val READ_ONLY_CLIENT_CANNOT_CHANGE: ArchRule = cannotChangeReturns(EafaClient::class.java)

        val RULES =
            listOf(
                CONNECTION_CHECK_ONLY_READS,
                ONLY_COMMANDS_SUBMIT,
                ONLY_OWNER_ENTRY_POINTS_REACH_COMMANDS,
                ENTRY_POINTS_ARE_NOT_AUTOMATIC,
                ENTRY_POINT_METHODS_ARE_NOT_TRIGGERED,
                PREPARATION_CANNOT_SUBMIT,
                READ_ONLY_CLIENT_CANNOT_CHANGE,
            )
    }
}
