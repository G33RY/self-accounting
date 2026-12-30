-- Spring Modulith's JDBC event publication registry (docs/spring-platform-adoption.md §2.3): one row
-- per event and listener, written in the publisher's transaction and completed when the listener
-- returns. Modulith's own v2 PostgreSQL schema, created here instead of by Modulith
-- (spring.modulith.events.jdbc.schema-initialization.enabled stays false). completion-mode archive
-- moves completed rows to event_publication_archive; the event-publications-prune job deletes them.
create table event_publication (
    id                     uuid        not null primary key,
    listener_id            text        not null,
    event_type             text        not null,
    serialized_event       text        not null,
    publication_date       timestamptz not null,
    completion_date        timestamptz,
    status                 text,
    completion_attempts    int,
    last_resubmission_date timestamptz
);
create index event_publication_serialized_event_hash_idx on event_publication using hash (serialized_event);
create index event_publication_by_completion_date_idx on event_publication (completion_date);

create table event_publication_archive (
    id                     uuid        not null primary key,
    listener_id            text        not null,
    event_type             text        not null,
    serialized_event       text        not null,
    publication_date       timestamptz not null,
    completion_date        timestamptz,
    status                 text,
    completion_attempts    int,
    last_resubmission_date timestamptz
);
create index event_publication_archive_serialized_event_hash_idx on event_publication_archive using hash (serialized_event);
create index event_publication_archive_by_completion_date_idx on event_publication_archive (completion_date);
