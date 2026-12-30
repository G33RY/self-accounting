package hu.gergoimre.selfaccounting.app.platform.i18n

import hu.gergoimre.platform.core.error.ErrorType
import hu.gergoimre.platform.web.error.ProblemDetailLocalizer
import org.slf4j.LoggerFactory
import org.springframework.context.NoSuchMessageException
import org.springframework.stereotype.Component
import java.util.Locale

/**
 * Every problem's `detail` in the request's language (spring-platform L1): the catalog entry named
 * by the error's code, the app's and the platform's alike, with the error's text parameters.
 * CatalogTest keeps an entry for every code in both languages.
 */
@Component
class CatalogProblemLocalizer : ProblemDetailLocalizer {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun localize(
        type: ErrorType,
        properties: Map<String, Any?>,
        locale: Locale,
    ): String =
        try {
            Catalog.render(type.code, textParams(properties), Language.of(locale))
        } catch (e: NoSuchMessageException) {
            // A code the catalogs lack must not turn the error into a failure of its own.
            log.warn("No catalog entry for error {}: {}", type.code, e.message)
            type.message
        }
}
