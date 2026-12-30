package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.platform.web.etag.ETagMismatchException
import hu.gergoimre.platform.web.etag.ETagSupport
import io.swagger.v3.oas.models.Operation
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.parameters.Parameter
import jakarta.servlet.http.HttpServletRequest
import org.springdoc.core.customizers.OperationCustomizer
import org.springdoc.core.utils.SpringDocUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.MethodParameter
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * The precondition of a conditional write (D6, docs/spring-platform-adoption.md §4.4). A controller
 * takes it as a parameter and hands it to the service, which, inside its transaction, calls [check]
 * with the version it read and then updates only the row still at that version ([lostRace] when none
 * is). So a stale `If-Match` and a write that lost a race are both `409 web.etag.version_mismatch`,
 * and a write without `If-Match` is `428 web.etag.if_match_required`.
 */
class IfMatch internal constructor(
    private val request: HttpServletRequest,
) {
    /** Passes when `If-Match` names [currentVersion]; ETagSupport decides, the app never parses ETags. */
    fun check(currentVersion: Any) = ETagSupport.requireIfMatch(request, currentVersion, required = true)

    companion object {
        /** The 409 of an update that found its row no longer at [expectedVersion]: another write won. */
        fun lostRace(expectedVersion: Any): Nothing = throw ETagMismatchException(ETagSupport.toETag(expectedVersion), null)
    }
}

/** [body] with its version as the `ETag`, which the next write sends back as `If-Match`. */
fun <T : Any> versioned(
    body: T,
    version: Any,
): ResponseEntity<T> = ResponseEntity.ok().eTag(ETagSupport.toETag(version)).body(body)

/**
 * Resolves an [IfMatch] parameter and documents it as the required `If-Match` header, unless the
 * operation documents the header itself (a write whose first call has no version to name).
 */
@Configuration
class IfMatchConfiguration : WebMvcConfigurer {
    init {
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(IfMatch::class.java)
    }

    override fun addArgumentResolvers(resolvers: MutableList<HandlerMethodArgumentResolver>) {
        resolvers.add(
            object : HandlerMethodArgumentResolver {
                override fun supportsParameter(parameter: MethodParameter) = parameter.parameterType == IfMatch::class.java

                override fun resolveArgument(
                    parameter: MethodParameter,
                    mavContainer: ModelAndViewContainer?,
                    webRequest: NativeWebRequest,
                    binderFactory: WebDataBinderFactory?,
                ) = IfMatch(checkNotNull(webRequest.getNativeRequest(HttpServletRequest::class.java)) { "not a servlet request" })
            },
        )
    }

    @Bean
    fun ifMatchHeader() =
        OperationCustomizer { operation: Operation, handler ->
            val documented = operation.parameters.orEmpty().any { it.name == HttpHeaders.IF_MATCH }
            if (!documented && handler.methodParameters.any { it.parameterType == IfMatch::class.java }) {
                operation.addParametersItem(
                    Parameter()
                        .`in`("header")
                        .name(HttpHeaders.IF_MATCH)
                        .required(true)
                        .description("The ETag of the version this write is based on; 409 when it is stale, 428 when missing")
                        .schema(StringSchema()),
                )
            }
            operation
        }
}
