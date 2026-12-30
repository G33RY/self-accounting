package hu.gergoimre.selfaccounting.app.platform.common

import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Table
import org.jooq.TableField
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

/**
 * A module's one-row state table (`id`, nullable value columns, `created_at`, `updated_at`). The row
 * has a fixed id, so the first write inserts it and later writes update it.
 *
 * With a [version] column (an ETag, D6) every write increments it; a missing row is version 0, so
 * the write that creates the row stores 1.
 */
class SingleRowTable(
    private val dsl: DSLContext,
    private val clock: Clock,
    private val table: Table<*>,
    private val version: TableField<*, Int?>? = null,
) {
    private val id = Ids.of("single-row", table.name)
    private val idField: Field<UUID> = column("id")
    private val createdAt: Field<OffsetDateTime> = column("created_at")
    private val updatedAt: Field<OffsetDateTime> = column("updated_at")

    /** The column's value; null while the row or the value is missing. */
    fun <T : Any> read(column: TableField<*, T?>): T? =
        dsl
            .select(column)
            .from(table)
            .where(idField.eq(id))
            .fetchOne(column)

    fun <T : Any> write(
        column: TableField<*, T?>,
        value: T?,
    ) {
        val now = clock.instant().utc()
        val insert =
            dsl
                .insertInto(table)
                .set(idField, id)
                .set(column, value)
                .set(createdAt, now)
                .set(updatedAt, now)
        val update =
            (if (version == null) insert else insert.set(version, 1))
                .onConflict(idField)
                .doUpdate()
                .set(column, value)
                .set(updatedAt, now)
        (if (version == null) update else update.set(version, version.plus(1))).execute()
    }

    /** The row's version; 0 while the row is missing. */
    fun version(): Int = read(versionColumn()) ?: 0

    /**
     * The row's version, locked until the transaction ends, so a write that read it is the only one
     * until it commits. A missing row is created first (version 0, every value null, as if missing),
     * because only an existing row can be locked.
     */
    fun lockVersion(): Int {
        val now = clock.instant().utc()
        dsl
            .insertInto(table)
            .set(idField, id)
            .set(createdAt, now)
            .set(updatedAt, now)
            .onConflictDoNothing()
            .execute()
        val column = versionColumn()
        return checkNotNull(
            dsl
                .select(column)
                .from(table)
                .where(idField.eq(id))
                .forUpdate()
                .fetchSingle(column),
        ) { "${table.name}.version is null" }
    }

    /** Sets the version of the row [lockVersion] locked. */
    fun setVersion(value: Int) {
        dsl
            .update(table)
            .set(versionColumn(), value)
            .where(idField.eq(id))
            .execute()
    }

    private fun versionColumn() = checkNotNull(version) { "${table.name} has no version column" }

    private inline fun <reified T> column(name: String): Field<T> =
        requireNotNull(table.field(name, T::class.javaObjectType)) { "${table.name} has no $name column" }
}
