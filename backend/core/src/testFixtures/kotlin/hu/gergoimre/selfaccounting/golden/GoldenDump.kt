package hu.gergoimre.selfaccounting.golden

import hu.gergoimre.platform.core.money.Money
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.math.BigDecimal
import java.time.temporal.TemporalAccessor

/** A number in a dump, kept as its plain text so the scale survives. */
internal data class Num(
    val text: String,
)

/**
 * Turns a value into a dump node: null, Boolean, [Num], String, List<Any?>, or a sorted Map<String, Any?>.
 * Objects are walked by their stored fields plus their computed properties (public no-argument getters
 * without a field); `$`-named, static and lazy fields are skipped.
 */
internal object Dump {
    private const val MAX_DEPTH = 64
    private const val GET = "get"
    private const val IS = "is"

    fun node(value: Any?): Any? = node(value, 0)

    private fun node(
        value: Any?,
        depth: Int,
    ): Any? {
        require(depth < MAX_DEPTH) { "Golden dump nested too deep (a cycle?)" }
        if (value == null) return null
        return scalar(value) ?: container(value, depth + 1) ?: if (isPlatformType(value)) value.toString() else objectNode(value, depth)
    }

    private fun scalar(value: Any): Any? =
        when (value) {
            is Boolean -> value

            is BigDecimal -> Num(value.toPlainString())

            // The amount alone, as the dumps held it before amounts became Money; the currency is a sibling field.
            is Money -> Num(value.amount.toPlainString())

            is Int, is Long, is Short, is Byte -> Num(value.toString())

            is Number -> Num(BigDecimal(value.toString()).toPlainString())

            is CharSequence, is Char -> value.toString()

            is Enum<*> -> value.name

            is TemporalAccessor -> value.toString()

            is ByteArray -> value.joinToString("") { "%02x".format(it) }

            else -> null
        }

    private fun container(
        value: Any,
        depth: Int,
    ): Any? =
        when (value) {
            is Map<*, *> -> value.entries.associate { (k, v) -> key(k) to node(v, depth) }.toSortedMap()
            is Set<*> -> value.map { node(it, depth) }.sortedBy { Render.json(it) }
            is Iterable<*> -> value.map { node(it, depth) }
            is Array<*> -> value.map { node(it, depth) }
            is Pair<*, *> -> listOf(node(value.first, depth), node(value.second, depth))
            is Triple<*, *, *> -> listOf(node(value.first, depth), node(value.second, depth), node(value.third, depth))
            else -> null
        }

    private fun isPlatformType(value: Any) = value.javaClass.name.startsWith("java.") || value.javaClass.name.startsWith("kotlin.")

    private fun key(k: Any?): String =
        when {
            k == null -> "null"
            k is Enum<*> -> k.name
            k is BigDecimal -> k.toPlainString()
            isPlatformType(k) -> k.toString()
            else -> Render.json(node(k, 0))
        }

    private fun objectNode(
        value: Any,
        depth: Int,
    ): Any {
        val classes =
            generateSequence<Class<*>>(value.javaClass) { it.superclass }
                .takeWhile { it != Any::class.java && it != Enum::class.java }
                .toList()
        val out = sortedMapOf<String, Any?>()
        for (field in classes.flatMap { storedFields(it) }) {
            field.isAccessible = true
            out[field.name] = node(field.get(value), depth + 1)
        }
        for ((name, getter) in classes.flatMap { computedProperties(it) }) {
            if (name !in out) out[name] = node(getter.invoke(value), depth + 1)
        }
        // A Kotlin `object` (no instance state): its name.
        return if (out.isEmpty()) value.javaClass.simpleName else out
    }

    private fun storedFields(type: Class<*>): List<Field> =
        type.declaredFields.filter {
            !Modifier.isStatic(it.modifiers) && !it.isSynthetic && '$' !in it.name && it.type != Lazy::class.java
        }

    private fun computedProperties(type: Class<*>): List<Pair<String, Method>> =
        type.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) && !it.isSynthetic && !it.isBridge }
            .filter { it.parameterCount == 0 && it.returnType != Void.TYPE && '$' !in it.name }
            .mapNotNull { method -> propertyName(method.name)?.let { it to method } }

    /** `getFoo` → `foo`, `isFoo` → `isFoo` (Kotlin's names), anything else → not a property. */
    private fun propertyName(method: String): String? =
        when {
            method.length > GET.length && method.startsWith(GET) && method[GET.length].isUpperCase() -> {
                method[GET.length].lowercase() + method.substring(GET.length + 1)
            }

            method.length > IS.length && method.startsWith(IS) && method[IS.length].isUpperCase() -> {
                method
            }

            else -> {
                null
            }
        }
}

/** A dump with ids replaced by ordinal placeholders (`<id:1>`) and hashes by `<hash>`. */
internal object Canonical {
    /** Field names that hold ids: `id`, `…Id`, `…Ids`, `…_id`, `…_ids`. */
    private val ID_KEY = Regex("^id$|Id$|Ids$|_id$|_ids$")
    private val HASH_KEY = Regex("(?i)hash$")

    fun of(
        node: Any?,
        idKeys: Set<String>,
    ): Any? = walk(node, Ordinals(), idKeys)

    private class Ordinals {
        private val seen = LinkedHashMap<String, Int>()

        fun of(value: String): String = "<id:${seen.getOrPut(value) { seen.size + 1 }}>"
    }

    private fun walk(
        node: Any?,
        ids: Ordinals,
        idKeys: Set<String>,
    ): Any? =
        when (node) {
            is Map<*, *> -> {
                node.entries
                    .associate { (k, v) ->
                        val name = k as String
                        name to
                            when {
                                HASH_KEY.containsMatchIn(name) && v != null -> "<hash>"
                                ID_KEY.containsMatchIn(name) || name in idKeys -> idValue(v, ids, idKeys)
                                else -> walk(v, ids, idKeys)
                            }
                    }.toSortedMap()
            }

            is List<*> -> {
                node.map { walk(it, ids, idKeys) }
            }

            else -> {
                node
            }
        }

    private fun idValue(
        node: Any?,
        ids: Ordinals,
        idKeys: Set<String>,
    ): Any? =
        when (node) {
            null -> null
            is String -> ids.of(node)
            is Num -> ids.of(node.text)
            is List<*> -> node.map { idValue(it, ids, idKeys) }
            else -> walk(node, ids, idKeys)
        }
}

/** Renders a dump node as indented JSON. */
internal object Render {
    fun json(node: Any?): String = StringBuilder().also { write(node, it, 0) }.toString()

    private fun write(
        node: Any?,
        out: StringBuilder,
        indent: Int,
    ) {
        when (node) {
            null -> {
                out.append("null")
            }

            is Boolean -> {
                out.append(node)
            }

            is Num -> {
                out.append(node.text)
            }

            is String -> {
                quote(node, out)
            }

            is Map<*, *> -> {
                block(node.entries.toList(), "{", "}", out, indent) { (k, v) ->
                    quote(k as String, out)
                    out.append(": ")
                    write(v, out, indent + 1)
                }
            }

            is List<*> -> {
                block(node, "[", "]", out, indent) { write(it, out, indent + 1) }
            }

            else -> {
                error("Unexpected golden node ${node.javaClass}")
            }
        }
    }

    private fun <T> block(
        items: List<T>,
        open: String,
        close: String,
        out: StringBuilder,
        indent: Int,
        item: (T) -> Unit,
    ) {
        if (items.isEmpty()) {
            out.append(open).append(close)
            return
        }
        out.append(open).append("\n")
        items.forEachIndexed { i, value ->
            out.append("  ".repeat(indent + 1))
            item(value)
            out.append(if (i < items.size - 1) ",\n" else "\n")
        }
        out.append("  ".repeat(indent)).append(close)
    }

    private fun quote(
        s: String,
        out: StringBuilder,
    ) {
        out.append('"')
        for (c in s) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
            }
        }
        out.append('"')
    }
}
