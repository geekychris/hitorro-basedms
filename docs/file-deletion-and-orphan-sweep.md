# File deletion and the orphan sweep (HITORRO-106, 4.9.0)

## Deleting content files

Deleting a document or version (`DMSSession.delete`), a rendition (`RenditionService.deleteRendition`) or replacing the
primary bytes (`RenditionService.replacePrimary`) now removes the content files of **File** stores too. Blob, Link and
Unmanaged stores are never touched (the bytes are in the database, or belong to someone else).

1. In the delete's own transaction the doomed `(store, file name)` pairs are written to the `pending_file_delete` table
   (`PendingFileDelete`). A rollback drops them with the rest.
2. A Content row is removed with the last version that uses it. Versions made from one another share Content rows
   (`versionableobject_contents`); deleting one version leaves a content another version still uses. Renditions belong
   to their primary and go with it.
3. After the commit `FileReaper` works through the queue in a session of its own. For each entry: if any Content row
   still names the file (a shared blob) it is kept and the entry dropped; otherwise the file is deleted. "Names the file"
   means a row of any store whose root holds it, with the file's path relative to that root (stores that share or nest a
   root, a store renamed since its rows were written). The check is made against the Content table, never the advisory
   `referenceCount` column, and a query error deletes nothing. A file that is already missing counts as deleted.
   Symbolic links are never deleted, nor files reached through a linked directory that leads out of the store.
4. A failed file delete never fails or undoes the delete. The entry stays, with `attempts` and `lastError` set, and is
   retried by every later reap, by every real sweep, and by `FileReaper.retryPending()`.

There is no trash or retention period: files go right after the commit. File names that would leave the store root are
refused (recorded as failures, never deleted).

## The orphan sweep

`OrphanSweep.run(adminSession, delete)` lists the files of every File store that no Content row references, and
reports count, bytes and a sample of paths per store (`SweepReport`). It is a **dry run unless `delete` is true**.

- Administrators only (`AccessDeniedException` for anonymous and non-admin callers, dry run or not).
- Files younger than the minimum age (default **1 hour**, by modification time) are skipped, so an upload whose row is
  not yet committed is safe. `run(session, delete, Duration)` takes another age (for tests and tools); the REST API
  does not accept less than 60 minutes.
- Fails closed: the full reference set (every Content row's file, of every store) is loaded before anything is
  deleted, and a query error aborts the run. Rows whose store is unknown keep any file of the same relative name.
- A real run deletes nothing in a store none of whose files the database references, and reports it as `refused`:
  that is what a DMS pointed at a wrong or empty database would see. Remove such files by hand if they really are
  orphans.
- Directories that are the root of another store (nested stores, Unmanaged stores) are not entered.
- Each candidate is checked against the database again just before it is removed. Symbolic links are never followed or
  removed, and nothing outside the store root is touched.
- A real run first retries the pending deletes. Rows without a file (orphan Content rows) are left alone: the sweep
  removes files only.

REST: `POST /api/v1/admin/files/orphan-sweep?delete=false&minAgeMinutes=60` in hitorro-dms-api (admin only).

The operator command `dms.removeorphanedfiles` is a dry run of the sweep that writes `rm` lines to its output file.
