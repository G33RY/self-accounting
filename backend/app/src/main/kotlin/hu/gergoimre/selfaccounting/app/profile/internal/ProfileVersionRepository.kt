package hu.gergoimre.selfaccounting.app.profile.internal

import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.ProfileVersionRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PROFILE_VERSION
import hu.gergoimre.selfaccounting.app.profile.api.ProfileVersion
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime

/** The `profile_version` rows: append-only, one per save. */
@Repository
class ProfileVersionRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    fun latest(): ProfileVersion? =
        dsl
            .selectFrom(PROFILE_VERSION)
            .orderBy(PROFILE_VERSION.VERSION.desc())
            .limit(1)
            .fetchOne(::map)

    fun all(): List<ProfileVersion> =
        dsl
            .selectFrom(PROFILE_VERSION)
            .orderBy(PROFILE_VERSION.VERSION.desc())
            .fetch(::map)

    /**
     * Appends [version]; null when that version already exists. Version numbers are unique, so of two
     * saves based on the same latest version only the first is stored: the second waits for the first
     * to commit and then inserts nothing.
     */
    fun insert(
        version: Int,
        profile: TaxpayerProfile,
        reason: String,
        actor: String,
    ): ProfileVersion? {
        val now = clock.instant().utc()
        return dsl
            .insertInto(PROFILE_VERSION)
            .set(PROFILE_VERSION.ID, ProfileVersionId.of(version).value)
            .set(PROFILE_VERSION.VERSION, version)
            .set(PROFILE_VERSION.PROFILE, JSONB.valueOf(json.write(profile)))
            .set(PROFILE_VERSION.REASON, reason)
            .set(PROFILE_VERSION.CREATED_BY, actor)
            .set(PROFILE_VERSION.CREATED_AT, now)
            .set(PROFILE_VERSION.UPDATED_AT, now)
            .onConflictDoNothing()
            .returning()
            .fetchOne(::map)
    }

    private fun map(r: ProfileVersionRecord) =
        ProfileVersion(
            version = checkNotNull(r.version) { "version is null" },
            profile = json.read(checkNotNull(r.profile) { "profile is null" }.data(), TaxpayerProfile::class.java),
            reason = checkNotNull(r.reason) { "reason is null" },
            createdBy = checkNotNull(r.createdBy) { "created_by is null" },
            createdAt = checkNotNull(r.createdAt) { "created_at is null" }.inUtc(),
        )
}
