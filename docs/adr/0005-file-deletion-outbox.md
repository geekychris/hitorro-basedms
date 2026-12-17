# ADR 0005: Deleting content files with an outbox, and an orphan sweep (HITORRO-106)

## Status
Accepted (4.9.0).

## Context
Deleting objects removed database rows but never the content files, so a 200Gi store only grew. Content rows are
shared between versions, and were never removed at all, so a file never became unreferenced.

## Decision
- **Outbox.** The files to delete are written to `pending_file_delete` in the delete's transaction and removed by a
  reaper after the commit. A crash between commit and file delete loses nothing; a failed delete is recorded and
  retried (on each reap and sweep). Chosen over in-memory retry (lost on restart) and over relying on the sweep alone
  (its age floor leaves failures lingering).
- **Reference rule.** A file is deleted only if no Content row of any store whose root holds it names it when the
  reaper runs (shared, nested or renamed stores keep their files); a query error deletes nothing. The `referenceCount` column is advisory and may drift. A Content row is removed with the last version that
  uses it (join table count), and its renditions with it.
- **No trash period.** The DMS has none; the enqueue point is the single place to defer if one is added.
- **Sweep.** Admin only (checked in the library and in the API), dry run by default, one-hour age floor, re-check
  before each delete, no symlinks, nothing outside the root, File stores only. Fails closed: the full reference set is
  loaded first, and a store none of whose files is referenced is refused rather than wiped (wrong or empty database).

## Consequences
Behaviour change: deletes now remove Content rows and files. One new table (created by the schema bootstrap). Old jars
ignore the table and simply stop deleting files.
