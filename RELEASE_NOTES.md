# Release notes

## 4.9.1 (HITORRO-107)

Fixed
- Startup no longer logs `scheduler ERROR: Job has bad jobclass: com.hitorro.util.core.events.EventSchedulerJob`.
  A root task whose class is missing or is not an `org.quartz.Job` (the stock `logpurger` entry names
  `EventSchedulerJob`, which stopped being a Quartz job when it moved to hitorro-core) is skipped with a WARN that
  names the job and the class. Nothing is lost: `SchedulerService` does not schedule config-defined jobs (its trigger
  building is disabled), so that entry never ran.

## 4.9.0 (HITORRO-106)

New
- Deleting an object, version or rendition (and replacing the primary bytes) now deletes the content files of File
  stores after the transaction commits. The files are queued in `pending_file_delete` in the delete's transaction, so a
  failed file delete never fails or rolls back the delete and is retried (every reap, every real sweep,
  `FileReaper.retryPending()`). A file that a Content row still names is kept (shared blobs).
- A Content row is removed with the last version that uses it (previously it stayed forever), with its renditions.
- `OrphanSweep.run(adminSession, delete)`: admin-only report (and, on request, deletion) of the files in File stores
  that no row references; dry run by default, skips files younger than one hour, never leaves the store root.
- `dms.removeorphanedfiles` works again, as a dry run of the sweep that writes `rm` lines.
- New table `pending_file_delete` (created by the schema bootstrap on H2, PostgreSQL and MySQL).

See docs/file-deletion-and-orphan-sweep.md and docs/adr/0005-file-deletion-outbox.md.

## 4.8.0 (HITORRO-102)

New
- `com.hitorro.basedms.search`: full-text and attribute search. `SearchService.search(session, SearchRequest)` finds
  documents, folders and containers by the words in their title, name, note and the extracted text of their primary
  content (txt, html, docx, pdf; the PDF rendition when the primary has no text), with filters for type, folder
  subtree, owner, creator, created and modified range, label, mime type, format and checked-out-by (all ANDed), sort by
  relevance, modified or title, and paging. Each `SearchHit` has the object, an HTML-safe snippet with `<mark>` around
  the match, and the folder path.
- Access is exactly that of a listing: Lucene only proposes candidates, and every candidate is checked against the
  database with the caller's session. Hidden hits are neither returned nor counted. The text of a file is guarded like
  the file: a caller with only BROWSE on an object finds it by its title, name, note and attributes, never by words
  that occur only in its content, and its snippet never quotes the content (content reads need READ).
- `SearchIndex` (Lucene 9.12; in memory, or in a directory with `SearchIndex.configure(path)`), `SearchIndexer.install()`
  to keep it current after commit, `SearchIndexer.reindexAll()` to rebuild it. Nothing is indexed until `install()` is
  called, and a failing index never fails or rolls back a mutation.
- `DMSSession.searchDirty` / `setSearchHook`: the post-commit hook the mutations use (new versions, check-in, lock,
  labels, owner, ACL, patches, renditions, move, link, delete).
- New dependencies declared: `lucene-core` and `lucene-analysis-common` 9.12.0 (already present transitively).

## 4.7.0 (HITORRO-98)

New
- `RenditionService.replacePrimary`: replaces the bytes of the primary content in place (same object, same version, no
  new version). The format is resolved again; generated renditions are deleted and queued again by the policies,
  attached ones stay. Needs write; refused with `LockedByAnotherUserException` (a `RenditionConflictException`) when
  another user holds the checkout. The new bytes are stored before the row changes, so a store failure keeps the old
  content. Audited as `AuditEvent.PrimaryReplace`.

## 4.6.0 (HITORRO-92)

New
- `RenditionService`: list renditions (primary first, then attached, generated, pending and failed), attach a
  user-supplied rendition, delete an attached or generated rendition. The primary rendition can never be deleted
  (`PrimaryRenditionException`); duplicates and deletes of a rendition a pending one depends on are refused
  (`RenditionConflictException`); an unknown rendition is `NoSuchRenditionException`.
- `TransformationService`: the target formats reachable from a format or from a content item, derived from the
  converter graph and filtered by registered formats and installed converters. No hard-coded list.
- `AssemblyService.listForRoot` (G14): the assemblies of a virtual document, newest first, unreadable ones omitted.
- `Node` carries the child's binding (current, label or fixed version) in the structure read (G16); only callers
  who may see the parent's versions get it.
- `FormatService` reads the registry as the system, so a realm filter no longer hides it from API sessions.

## 4.4.1

- **Fix: applications failed to start on 4.4.0.** `RenditionPolicy.descriptors` points at `RenditionDescriptor`, which was not registered with the production session factory. Start-up failed with "Association ... targets the type 'RenditionDescriptor' which does not belong to the same persistence unit". The tests build their own session factories, so they missed it. `RenditionDescriptor` is now in `SupportEntities.ALL`, and `HibernateService` no longer adds a class twice when a site also lists it as a persisted type.
- New `SupportEntitiesTest`: every entity a support entity references must be registered, either as a DMS type or in `SupportEntities.ALL`.

## 4.4.0 (HITORRO-76, DMS phase 3)

New
- Folder tree: `Folder.parentFolder`, `path` (materialised, indexed), names up to 255 characters, unique per parent
  (ignoring case). `FolderService`: `resolvePath`, `mkdirs`, `createFolder`, `move`, `link`, `unlink`, `listChildren`
  (ACL-filtered, folders first, paged), `rename` (one transaction, descendants rewritten in chunks).
- The primary folder of an object is its `owningContainer`; other `containers` are links. New versions keep both.
  A new object takes the ACL of its folder, else of the nearest ancestor folder that has one.
- Formats: entity `Format`, seeded from the MIME types of the transformer graph plus `png_thumb`; `Content.format`
  and `Content.pageModifier`; `RenditionDescriptor.targetFormat`, `modifier`, `options`. `format.backfill` command.
- Rendition policy: `RenditionPolicy`, `PolicyService` (default policy: PDF and a 256 px PNG of page 1 for office
  documents), `RenditionPlanner` (shortest conversion chain), `RenditionService` (runs after the commit of a create or
  check-in; status, error, source and retries with backoff 1, 2, 4, 8, 16 minutes on the transcoder queue;
  `requestRendition` / `openRendition` for on-demand). Renditions are read with the READ check of their content.
- `FolderMigration` (start-up, idempotent, `-Dhitorro.dms.migrate-phase3=false` turns it off), log in `folder_migration_log`.

Changed
- `BaseUtil.getLeafFolder` is a wrapper over `FolderService`. A new version no longer carries renditions forward.
- `Folder` and `Content` serialization is version 2 (4.4.0 reads 1 and 2, 4.3.0 cannot read 2). `TransformJobParameters` is version 4.
- `RenditionService.requestRenditionOfContent` / `openRenditionOfContent` (by content id), `FolderService.NameTakenException`.
- `ContentTypeCache.register`; `DMSSession.afterCommit` and `addVersionListener`.

Upgrade
- New tables `format`, `rendition_policy`, `rendition_policy_descriptor`, `folder_migration_log`; new nullable columns
  on `Folder`, `Content` and `RenditionDescriptor`. `Folder.name` is widened by the migration.
- Folders that were nested by linking keep their nesting; folders with no place go under a cabinet `Legacy`; see the log.
- The REST endpoints (`/api/v1/folders`, `/objects/{guid}/move|link|unlink`, `/contents/{id}/renditions/{format}`) are in
  hitorro-spring-boot (branch `sdlc/hitorro-76-...`, pinned to 4.4.0: release this first). That repository adds
  `SupportEntities.ALL` (ACL, audit, `Format`, `RenditionPolicy`, `FolderMigrationLog`) to its Hibernate entity list.
  The contract is in docs/adr/0003.
- Behaviour kept: `BaseUtil.getLeafFolder(path, true, session)` still lets any user create the first path segment, as in
  4.3.0. `FolderService.mkdirs(session, path)` (and so the REST API) needs an administrator for a cabinet.
- Fixed in this release: `FormatBackfillCommand` matched contents by `ContentType.guid`, but `contentTypeLiteral` holds
  the soft guid (`03:s:application/pdf`); it now reads the MIME type from the literal.
- Rollback to 4.3.0 leaves the new tables and columns unused.

## 4.3.1

Fixed
- Folder listing (`Container.getList()`, `getIterator()`, `getQuery()`) failed with "Ambiguous unqualified attribute
  reference 'id'". Since phase 1 (4.1.0, HITORRO-74) the `orderBy` given to `Container(Class, String)` is applied (before, a format bug dropped
  it), and `Folder` and `Forum` pass `"id"`; next to the join on the container a bare `id` is ambiguous, so Hibernate
  refused every folder or forum listing, with security on or off. Unqualified order-by attributes are now qualified with
  the contained object's alias (`s.id`), and a container whose stored query has the unqualified form (created by
  4.3.0) is corrected when the query is built. Listings are ordered by the contained object's id.

## 4.3.0 (HITORRO-75, DMS phase 2)

New
- Per-object ACLs (`Acl`, `AclEntry`; levels BROWSE to DELETE plus extended permits), enforced by a Hibernate filter.
- Symbolic version labels, the system-maintained CURRENT label and the virtual LATEST.
- Check-out / check-in with an exclusive lock on the current version; `ObjectLockedException`.
- Several branches from one version (1.0.1.0, 1.0.2.0, ...); delete and tree walks are branch-aware.
- Audit trail (`AuditEvent`, append-only), `view_audit` permission.
- `Phase2Migration` (runs at start-up, idempotent; `-Dhitorro.dms.migrate-phase2=false` turns it off) and
  `AclBackfillCommand`.

Security (HITORRO-80)
- User rows are visible only to the user, administrators and the system; the password hash is never returned or serialized.
- Hidden objects no longer leak through counts, subqueries or joins.

Changed / deprecated
- HQL rewriting is gone; `SecurityService.applyReadFilter` and `bind` are deprecated and return the query unchanged.
  `RealmSecurityService` is deprecated.
  **Custom `SecurityService` implementations lose their row filtering:** `applyReadFilter`/`bind` are no longer called, so a
  service that relied on them must express its rule through ACLs (or the `dmsAccess` filter). A warning is logged once when
  such a service is configured.
- `VersionableObject.setBranchVersion` is a deprecated no-op; `getBranchVersion` names the first branch.
- `CheckoutService.checkinWith(session, version, ContentWriter, kind, keepLock)` stores new content on the version a check-in makes.
- Fixed: a new version (major, minor, branch) of a Document used to be a plain `VersionableObject` without its title; it is now a copy of the same class.
- `createBranchVersion(DMSSession, boolean)` and `visitVersionTree(DMSSession, visitor)` are the session-explicit forms.
- Sessions run at READ COMMITTED unless the Hibernate configuration sets `hibernate.connection.isolation`
  (`HibernateUtil.setReadCommittedByDefault`). On MySQL, whose default is REPEATABLE READ, the re-reads after a row lock
  (branch numbers, labels) saw a stale snapshot and a refused check-out kept the row locked. A SessionFactory handed
  over by Spring (hitorro-spring-boot's bridge) keeps its own pool's setting: on MySQL, set READ COMMITTED there.
- Fixed: on a fresh database the start-up `Phase2Migration` failed ("NULL not allowed for column CANONICALGUID"):
  it runs inside `HibernateService.init`, before `BaseDMSService` is initialized, so the BeforePersist trigger that
  makes a new root its own canonical version did not run for the `view_audit` permission. A new root version now gets
  `canonicalGuid`/`canonical` on persist whenever it has a guid, trigger or not.
- The support entities (`Acl`, `AclEntry`, `VersionLabel`, `AuditEvent`) are not DMS types and need no type
  definitions in an application's config; the Hibernate listeners no longer ask the TypeManager about them (which
  logged "No type found for class ... trying to execute trigger" on every load and persist).

Upgrade
- New tables `acl`, `acl_entry`, `version_label`, `audit_event` and new columns on `versionable_object` (owner, acl, lock).
- Rows without an ACL keep the realm rule. Rollback to 4.2.0 leaves the new tables and columns unused.
