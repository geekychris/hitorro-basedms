# ADR 0003: Folder tree with paths and multi-filing, formats, rendition policy

Status: proposed (HITORRO-76, DMS phase 3; builds on ADR 0002)

## Context

Folders were flat containers: `Folder.name` held 20 characters, nesting was done by linking a folder into another one
(`containers`), there was no path and no uniqueness, and `BaseUtil.getLeafFolder` walked the links with one query per
segment. A content's type was a content type literal only. `RenditionDescriptor` existed and nothing used it, and
renditions were made by calling a transformer by hand. Phase 3 needs a real tree (paths, move, rename, links), formats as
data, and renditions that follow policy.

## Decision

1. **Tree.** `Folder` gets `parentFolder` (null for a cabinet), `name` of up to 255 characters and a materialised `path`
   (`/Projects/Hitorro/Specs`, at most 700 characters so that it can be indexed on MySQL). The primary location of any
   object is its `owningContainer`; for a folder that is its parent. The primary folder is also one of the object's
   `containers`, so the older container queries (`Container.getQuery`) keep finding it; every other container is a link
   (multi-filing). New versions keep both. `FolderService` is the API: `resolvePath`, `mkdirs`, `createFolder`, `move`,
   `link`, `unlink`, `listChildren` (folders first, then objects, paged), `rename`. `BaseUtil.getLeafFolder` is now a wrapper.
2. **Unique names per parent.** A unique index on `path_hash`, the SHA-256 of the lower-cased path, null on superseded
   versions. Not `unique(parent_folder_id, name)`: a null parent (cabinets) is never equal to another null on PostgreSQL
   and MySQL, so two cabinets could share a name, and every old version row of a folder would clash with the live one.
   Hashing also keeps the key short on MySQL. Names are compared ignoring case. A new version of a folder is made with
   `FolderService.supersede`, which clears the old hash before the new row takes it.
3. **Rename and move.** One transaction, the descendants are found level by level (by parent id, in chunks of 1000) and
   rewritten with one bulk UPDATE statement each (not JDBC batching: that needs a system session, and a rename is an ordinary user's call; a subtree of 200,000 is 200,000 statements, which is why bigger ones are refused). Folder entities already loaded in the session are stale after a rename, so callers re-read them; readers never see a half renamed tree and a failure rolls everything back. A tree of
   more than 200,000 folders is refused for ordinary users.
4. **Access.** Listings go through the session's access filter (nothing below BROWSE is returned or counted). Move needs
   the CHANGE_LOCATION permit on the object and RELATE on the target; link and unlink need RELATE on the folder and
   BROWSE on the object; creating a folder needs RELATE on the parent, a cabinet an administrator. A new object takes the
   ACL of its primary folder, else of the nearest ancestor folder that has one (`AclService.inheritFor`), else the
   type default. Moving never changes an ACL.
5. **Migration (`FolderMigration`, at start-up like `Phase2Migration`, idempotent, `-Dhitorro.dms.migrate-phase3=false`
   turns it off).** Widens `Folder.name` (hbm2ddl update never widens), creates the indexes if missing, and gives every
   folder without a path a place. `isRootLevel` folders become cabinets. **Deviation from the ticket text, to be
   confirmed by the reviewer:** the ticket says "the rest are placed under a Legacy cabinet". Folders that 4.3.0 nested by
   linking one folder into another keep that nesting (the lowest linked folder id wins), then a folder's owning
   container if it is a folder, and only folders with neither go under `Legacy`, as do folders in a loop or with a path
   that is too long. Flattening everything under Legacy would destroy the structure the data already has. Sibling name
   clashes get " (2)", " (3)". Every decision is a row of `folder_migration_log`. Objects other than folders are not touched.
6. **Formats.** Entity `Format` (`name`, `mimeType`, `extension`, `isRenderable`, `description`), seeded from the MIME
   types of the `ConvertionEdge` graph plus `png_thumb`. `Content` gets `format` and `pageModifier` (`thumb_256`,
   `page_3`); `contentTypeLiteral` stays and is filled by `setFormat`. `RenditionDescriptor` gets `targetFormat`,
   `modifier` and `options`; width, height and the format string stay readable. New code uses descriptors.
7. **Rendition policy.** `RenditionPolicy` (type, optional folder prefix, source format, descriptors, trigger, priority).
   After a create or a check-in has committed (`DMSSession` calls its version listeners after commit),
   `RenditionService` selects the matching policies, plans for every wanted rendition the shortest chain of
   `ConvertionEdge`s (breadth first, deterministic ties) and makes one `Content` row per step: a child of the version's
   primary content with a status (`pending`, `ready`, `failed` and the error), the content it was made from and its
   modifier. Every step is a `TransformJob` on the existing transcoder queue. A conversion step that two wanted renditions
   share (docx to pdf for the PDF and for its thumbnail) is made once. `ON_CHECKIN` also fires on the first version,
   `ON_CREATE` only on the first, `ON_DEMAND` never by itself. The default policy makes a PDF and a 256 px PNG of page 1
   for office documents.
8. **Failure.** The work runs after the commit and catches everything: a missing transformer fails the rendition, never
   the create or check-in. A failed step keeps its error on the row, is audited (`rendition-failed`, `rendition-ready`)
   and is retried by the queue after 1, 2, 4, 8 and 16 minutes, then left failed. Asking for it on demand queues it again.
9. **Versions.** Renditions are not copied to a new version (version creation copies only contents that are not
   renditions) and the policy makes the new version's own; an old version keeps its renditions.
10. **Reading a rendition** is judged by the READ check of its primary content (`DMSSession.canReadContent`).

## REST contract (hitorro-spring-boot, branch of the same name)

The controllers live in hitorro-spring-boot (`FoldersController`, `FilingController`, `RenditionsController`). They are
thin over the services here, and that branch pins basedms 4.4.0, so it builds only once 4.4.0 is released (or installed
locally). Merge and release this repository first.

| Request | Service | Answers |
|---|---|---|
| `GET /api/v1/folders?path=` | `FolderService.resolvePath` | 200, 400 bad path, 404 none or not visible |
| `GET /api/v1/folders/{guid}/children?page=&size=` | `FolderService.listChildren` | 200 (folders first, nothing below BROWSE), 404 |
| `POST /api/v1/folders` `{path}` or `{parent, name}` | `mkdirs` / `createFolder` | 201, 400, 403 (cabinet needs an administrator), 404 parent, 409 name taken |
| `POST /api/v1/objects/{guid}/move` `{from?, to}` | `FolderService.move` | 200 with the locations, 400 (cycle, not in `from`), 403, 404, 409 |
| `POST /api/v1/objects/{guid}/link`, `/unlink` `{folder}` | `link` / `unlink` | 200, 400 (primary cannot be unlinked), 403, 404 |
| `GET /api/v1/contents/{id}/renditions/{format}?modifier=` | `requestRenditionOfContent` / `openRenditionOfContent` | 200 bytes (Range works), 202 + `Retry-After` while queued, 422 when it cannot be made, 404 not readable or unknown, 400 unknown format |

Mapping: `AccessDeniedException` is 403 on an object the caller can see and 404 where the caller cannot see it (renditions
always 404, as for a content download); `FolderService.NameTakenException` is 409; other `IllegalArgumentException` 400.
The error text of a converter stays on the rendition row (it can name paths) and is not put in the response.
`POST /api/v1/objects` with a folder as `container` now creates the object with that folder as its primary location, and a
folder in a folder through `FolderService`.

## Alternatives considered

- **Path as the only structure (no parent column).** Rename would need string surgery on every row, and referential
  integrity is lost. Rejected; the path is a derived, indexed copy.
- **Closure table for descendants.** Fast subtree queries, but every move rewrites many closure rows and it is one more
  table to keep correct. The path with a prefix index serves the same queries at this scale. Rejected for now.
- **`unique(parent_folder_id, name)`.** See 2.
- **Everything under Legacy in the migration.** See 5.
- **A new job queue for renditions.** The transcoder queue already retries with a delay; a second one would duplicate it.
  Rejected.
- **Renditions in their own table.** They are `Content` rows already (child of the primary content), so they get the
  content access check, storage and serialization for free. The status columns are nullable on `Content`.
- **Running the policy inside the check-in transaction.** A failure or a slow converter could then fail or delay the
  check-in. Rejected; it runs after the commit.

## Consequences

- All schema changes are nullable columns or new tables; 4.3.0 still runs on a migrated database, except that it cannot
  read serialization version 2 of `Folder` and `Content` (4.4.0 reads both).
- Content added to an object in a later transaction than the one that created it is not rendered automatically (the
  policy runs at the commit that persists the object or version); ask for it on demand.
- `hitorro-spring-boot` needs `Format`, `RenditionPolicy` and `FolderMigrationLog` in its Hibernate entity list when it upgrades
  (`com.hitorro.basedms.db.SupportEntities.ALL` lists them with the ACL and audit tables).
- `BaseUtil.getLeafFolder(path, true, session)` keeps the 4.3.0 behaviour that any user may create the first segment of
  the path (import and post code relies on it); `FolderService.mkdirs(session, path)` and the REST API require an
  administrator for a cabinet.
- A name clash is reported without saying whether the clashing folder is visible to the caller; the fact that the name is
  taken is inherent to a unique name.

## Notes from review

- A check-in that does not replace the content shares the primary `Content` row with the previous version, so its
  renditions are the same rows (nothing to regenerate). A check-in with new content, or a new upload, gets new
  renditions from the policy; the old version keeps its own. This is intended.
- `mkdirs` answers `NameTakenException` both for a taken name and for an existing folder the caller cannot browse, so the
  difference cannot be used to probe for folders.
- Merge order: release hitorro-basedms 4.4.0 first, then the hitorro-spring-boot PR (it pins 4.4.0). The MySQL variants
  of the tests and the REST layer's forbidden-action checks need the operator's Docker matrix before merge.
