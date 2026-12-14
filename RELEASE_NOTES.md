# Release notes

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
