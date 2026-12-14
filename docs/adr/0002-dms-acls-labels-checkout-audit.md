# ADR 0002: Per-object ACLs, symbolic version labels, check-out/check-in, multiple branches, audit trail

Status: proposed (HITORRO-75, DMS phase 2; also closes the HITORRO-80 must-fix items)

## Context

Phase 1 decided access by realm only. Phase 2 needs per-object access control lists, movable symbolic labels on
versions, an exclusive check-out, more than one branch from a version, and an audit trail. HITORRO-80 also required that
user rows are private, that the existence and count of hidden objects do not leak, and an inventory of collections of
plain values. The phase 1 mechanism (rewriting HQL text and post-filtering rows) could not carry per-object rules: the
rewrite only reached the root entity of a query.

## Decision

1. **ACL model.** `Acl` (named, optionally a template) has `AclEntry` rows: accessor (user, role, owner, world), an
   access level and extended permits. Levels are ordered NONE < BROWSE < READ < RELATE < VERSION < WRITE < DELETE; the
   integer values are fixed and stored. Extended permits are bits (change permission 1, change owner 2, change location
   4, execute lifecycle 8, delete object 16). The effective level is the maximum over matching entries; permits are the
   union. Administrators and system sessions bypass; the realm stays an extra AND condition. Rows without an ACL
   (`acl_id` null) follow the phase 1 realm rule, so existing data keeps working untouched.
2. **Enforcement in the database, by a Hibernate `@Filter`.** `dmsAccess` is declared on `VersionableObject` and `Content`
   and applies to every reference of the entity in a query, including subqueries and joins. Its SQL is generated from
   one place (`AccessFilter`), and a generated matrix test checks it against the Java evaluation (`canRead`) for every
   principal. The HQL rewriter and `HqlClauses` are removed; the old `SecurityService.applyReadFilter` and `bind` remain as
   deprecated hooks that return the query unchanged. The row post-filter stays as a second line.
3. **User rows** are readable only by the user, administrators and the system. The password hash and activation token
   are never serialized and never returned, not even to administrators; HQL naming them is refused for non-system
   sessions; `User.authenticate` (system sessions) is the one way to check a password.
4. **Version labels** are rows (`version_label`) unique on (tree, label). CURRENT is a row maintained by the system;
   LATEST is virtual (head of the main line). Both names are reserved. Label changes of one tree are serialised by a row
   lock on the tree root.
5. **Branches.** A branch child is a row whose parent is the version and that is not its next version. Branches are
   numbered by the highest existing number plus one (1.0.1.0, 1.0.2.0, ...), under a row lock, so numbers are not reused and
   concurrent callers get different ones. `branchVersion` stays as a compatibility pointer naming the first branch only;
   all walks and deletes go through the branch-aware tree code.
6. **Check-out** is a lock on the CURRENT version (or the head of a branch), in columns of `versionable_object`, taken by
   one conditional SQL update so exactly one caller wins. Writes and deletes by anyone else raise `ObjectLockedException`
   (unchecked, an `AccessDeniedException`). Check-in makes one new version, moves CURRENT and releases the lock;
   administrators can break a lock.
7. **Audit trail.** `AuditEvent` is immutable and append-only, written in the transaction of the action it records, so a
   rollback writes nothing. Reading content is the exception: it goes through a bounded queue with a synchronous fallback
   when the queue is full.
8. **Migration** (`Phase2Migration`, JDBC, chunked, idempotent) adds CURRENT labels to existing trees, owners from
   `creator`, the system ACLs and the audit permission. `AclBackfillCommand` assigns ACLs by type or container.

## Alternatives considered

- **Keep rewriting HQL.** Rejected: it cannot reach subqueries and joins reliably, and every new query shape is a new
  leak.
- **A database feature (PostgreSQL row-level security).** Rejected: not portable to MySQL and H2, which this library
  supports.
- **Filter only in Java after the query.** Kept only as a backstop: counts and pagination would be wrong.
- **Labels as a map column on the version.** Rejected: no uniqueness per tree, no cheap lookup by label.
- **Lock by `SELECT ... FOR UPDATE` held for the check-out.** Rejected: it holds a transaction for hours.
- **Audit asynchronously for everything.** Rejected: a lost event for a change that happened is not acceptable;
  only content reads, which are high volume and have no state to roll back, are queued.

## Consequences

- Queries are filtered without touching their text; new entities that extend `VersionableObject` are covered.
- Existing data needs no migration to stay readable; the migration only adds what phase 2 needs.
- Rollback: 4.2.0 ignores the new tables and columns. Objects created under 4.3.0 with an ACL are, to 4.2.0, ordinary
  objects of their realm; the ACL no longer protects them there.

## Known limits

- Loads by primary key (`session.get`, lazy associations) are not filtered by the Hibernate filter; they are guarded by the
  session's `canRead` checks. A caller that takes an object from an association walks past the filter.
- Collection filters on many-to-many and joined-subclass targets fail in Hibernate 7; those collections rely on the target
  entity's filter (see `CollectionLeakInventoryTest`).
- Read-content events can be lost if the process dies with events still queued.
- Rows without an ACL follow the realm rule, which is coarser than ACLs; the backfill command exists to remove them.
- Changes flushed by an auto-flush outside `commit` and `update` are not audited as updates.
- The performance of the filter on PostgreSQL at 100,000 objects is not measured in this sandbox (no PostgreSQL).
