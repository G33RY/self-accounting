package hu.gergoimre.selfaccounting.app

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.vat.VatEngine
import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.modulith.Modulithic
import kotlin.system.exitProcess

@SpringBootApplication
@ConfigurationPropertiesScan
@Modulithic(systemName = "self-accounting", sharedModules = ["platform"])
class App {
    @Bean
    fun ruleBook(): RuleBook = RuleBook.DEFAULT

    @Bean
    fun vatEngine(ruleBook: RuleBook): VatEngine = VatEngine(ruleBook)

    @Bean
    fun atalanyEngine(ruleBook: RuleBook): AtalanyEngine = AtalanyEngine(ruleBook)
}

fun main(vararg args: String) {
    val context = runApplication<App>(*args)
    // The deploy's migration run ends once the schema and the configured rows are in place.
    if (context.getBean(AppProperties::class.java).migrateOnly) exitProcess(SpringApplication.exit(context))
}
