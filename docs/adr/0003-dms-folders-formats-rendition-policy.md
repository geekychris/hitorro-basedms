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
   rewritten with one statement each; readers never see a half renamed tree and a failure rolls everything back. A tree of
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

## REST contract (implemented in hitorro-spring-boot, not in this change)

The Spring controllers live in hitorro-spring-boot, which pins basedms 4.2.0 and cannot build against this change until it
is released; they are a follow-up. They are thin over the services here:

| Request | Service |
|---|---|
| `GET /api/v1/folders?path=` | `FolderService.resolvePath` (404 when null) |
| `GET /api/v1/folders/{guid}/children?page=&size=` | `FolderService.listChildren` |
| `POST /api/v1/folders` `{parent, name}` or `{path}` | `createFolder` / `mkdirs` |
| `POST /api/v1/objects/{guid}/move` `{from, to}` | `FolderService.move` |
| `POST /api/v1/objects/{guid}/link`, `/unlink` `{folder}` | `link` / `unlink` |
| `GET /api/v1/contents/{id}/renditions/{format}?modifier=` | `RenditionService.requestRendition`: READY 200 with `openRendition`, PENDING 202, FAILED 409 with the error |

Mapping: `AccessDeniedException` 403, `IllegalArgumentException` 400 (a name clash 409).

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
- `hitorro-spring-boot` needs `Format`, `RenditionPolicy` and `FolderMigrationLog` in its entity lists when it upgrades.
