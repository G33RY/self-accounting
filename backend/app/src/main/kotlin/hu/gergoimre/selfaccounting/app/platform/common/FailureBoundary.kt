package hu.gergoimre.selfaccounting.app.platform.common

/**
 * The failure boundary of work that must outlive one failing item: a Telegram poll or update, an
 * intake mail, the returns' recompute after an invoice change. Whatever runtime exception [item]
 * throws comes back as the [Result]'s failure, and the caller says what happens to it (log, retry,
 * alert); an Error or a checked exception is not caught.
 */
inline fun <T> isolatingFailure(item: () -> T): Result<T> = runCatching(item).onFailure { if (it !is RuntimeException) throw it }
