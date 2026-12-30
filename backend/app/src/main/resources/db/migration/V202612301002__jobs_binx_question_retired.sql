-- The binx-question job is replaced by quarterly-statement-reminder. A schedule row with no job of its
-- name is never run, and a claim it held would be re-expired on every tick, so the row goes; its runs
-- stay in job_run as the journal's history.
delete
from scheduled_job
where name = 'binx-question';
