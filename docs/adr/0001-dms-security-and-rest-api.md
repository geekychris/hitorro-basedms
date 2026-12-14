# ADR 0001: DMS security and REST API

Status: accepted (phase 1: HITORRO-74; query-path enforcement: HITORRO-80). The query-rewriting part is superseded by [ADR 0002](0002-dms-acls-labels-checkout-audit.md) (proposed), which replaces it with a Hibernate filter.

## Context

The DMS stored objects with a `realm` but enforced nothing: any session could read, write or delete any object, and
several paths built HQL from strings. Phase 1 (HITORRO-74) added a `SecurityService` with realm semantics, a
`DMSPrincipal` for the caller, hashed passwords, API tokens and the first REST endpoints. Enforcement is switched on per
session with a security model (`DMSRealmSecurityModel`); sessions with the open model behave as before.

Realm semantics: an administrator reads everything; anyone else reads the objects of their realm and the objects
without a realm; an anonymous principal reads nothing. Entities that are not `VersionableObject` have no realm
(tokens, stores, users' side tables) and are not restricted by realm.

## Decision: query-path enforcement (HITORRO-80)

Every way to get rows out of a session goes through the session's `SecurityService`.

1. **`createQuery` is secured by default.** With security on, `DMSSession.createQuery(hql)` and
   `createQuery(hql, type)`
   - add the principal's read predicate to the root entity, only when that entity is a `VersionableObject` (Hibernate
     rejects a `realm` predicate on any other entity), and bind its parameter;
   - return a query whose `list`, `stream`, `uniqueResult`, `getSingleResult` and friends drop every row that holds an
     object the principal may not read (so entities reached through a join or select list are covered too);
     `scroll` is refused because it cannot be filtered;
   - throw `SecurityException` for HQL the scanner cannot rewrite safely: set operations (`union`, `intersect`,
     `except`), a leading `with`, a from clause that is not an entity, an un-aliased root next to a join, unbalanced
     parentheses or quotes, unterminated comments, a backslash inside a quote. Administrators and sessions with the
     open model are not affected.
   With security off the plain Hibernate query is returned, unchanged.
2. **The unfiltered query is `createUnsecuredQuery`**, named so it cannot be used by accident. It is for core code that
   must see every row (today: `VersionableObject.unlinkFromVersionTree`). `QueryPathGuardTest` fails the build when a
   file outside its allow-list calls it, and each allow-list entry carries the reason.
3. **Raw SQL needs a system session.** `doJdbcWork` and `createSQLQuery` throw `SecurityException` unless the session
   is a system session, whatever the security model. A system session comes from
   `DMSSessionFactory.getSystemSession()` and acts as `DMSPrincipal.SYSTEM`. The system principal is recognised by
   identity (`isSystem()` is `this == SYSTEM`), never by value, because records compare by value and a forged
   `new DMSPrincipal("system", ...)` must not qualify; `setPrincipal(SYSTEM)` is refused.
4. **No caller-built query text.** `findAll`, `findOne` and `findFirst` take a constant constraint with named
   parameters and a parameter map. Literals, quotes, semicolons, comments and backslashes in the constraint are
   rejected, as is a `:name` with no value or a value that no `:name` uses. `getObjects(Class, String, ...)`,
   `getObject(Class, String, ...)` and `getSingleObject(Class, String, ...)` are deprecated (they still work and are
   still filtered); nothing in this repository calls them. `NoStringBuiltQueriesTest` scans the new methods too.
5. **API tokens.** `ApiToken` has no realm, so the realm predicate does not apply to it. Through a plain query
   (`createQuery("from ApiToken")`) tokens are administrator-only: `RealmSecurityService.canRead` refuses them to
   everyone else, so no signed-in user can list other users' tokens. The token API does its own checks and reads
   unfiltered (it is on the `createUnsecuredQuery` allow-list):
   - `findByRawToken` works on any session, including the anonymous one authentication runs on, so a valid token is
     never hidden by realm filtering. The raw token is the credential and only its hash is compared, so the lookup
     reveals nothing the caller does not already hold.
   - `forUser` and `findByPrefix` are for the owner, an administrator or a system session; anyone else gets a
     `SecurityException` (for `findByPrefix` also when the prefix is unknown, so ids cannot be probed).

### Why a scanner and not Hibernate's parser

Hibernate's HQL AST (SQM) is an internal API that changes between releases, and a rewrite through it would tie the
library to one Hibernate version. `HqlClauses` stays a small tokenizer (comments, single/double/backtick quotes,
parentheses) and fails closed on what it does not understand; `HqlClausesTest` covers subqueries, `union`, quoted
keywords, comments and nested parentheses. A Hibernate `@Filter` on `VersionableObject` would enforce the predicate for
every query including joins and subqueries and is the recommended follow-up, together with per-object ACLs
(HITORRO-75).

### Known limits

- The predicate is added to the root entity only. Entities reached by a join or a second root are covered by the result
  post-filter, which judges entities only. So with a join or a second root a non-administrator may select only entity
  aliases or expressions of the root alias (`select count(s) from VersionableObject s join s.containers c` is fine,
  `select d.guid from Container k, Document d` throws `SecurityException`); without that rule such a scalar returned
  every realm's values (found in the operator review). What remains observable: a `where` condition or subquery on a
  joined or sub-selected entity (`exists (select 1 from Document d where d.realm = 'r1')`), and the row multiplicity
  a join adds to an aggregate of the root. These are existence/count oracles, not data reads; a Hibernate `@Filter`
  (below) closes them.
- Post-filtering happens after paging: a page can be shorter than requested. The root predicate keeps this to joins.
- Result methods other than `list`, `stream` and the single-result family (for example `getResultCount`) are not
  filtered by the post-filter; the root predicate still applies to them.
- `DMSSessionFactory.getSystemSession()` gives full access. It is public only because the callers are spread over
  several packages of this jar; it checks its caller (`StackWalker`) and throws `SecurityException` unless the calling
  class comes from the same code source (jar/classes directory) as the factory, so application and downstream code
  cannot obtain it. Code deliberately placed on the same classpath entry (or a shaded copy of the library) is not
  stopped: this is a guard against misuse, not a sandbox. `QueryPathGuardTest` also keeps an allow-list of the files in
  `src/main/java` that may call it; adding a caller needs a reviewed entry with the reason. Tests of this repository use
  the package-private `systemSession()` through `SystemSessions`.
- Callers outside this jar cannot obtain a system session, so raw SQL (`doJdbcWork`, `createSQLQuery`) is no longer
  available to them at all. No consumer in the hitorro-* repositories calls either (checked 2026-12-13).

## Consequences

- Version 4.2.0, not 5.0.0: no public method is removed or renamed and the API stays source-compatible. What changes
  is behaviour that is stricter for security: with security on, `createQuery` is filtered and some HQL throws;
  `doJdbcWork` and `createSQLQuery` throw on non-system sessions in every mode; token listing and lookup by id need
  the owner, an administrator or a system session. No hitorro-* consumer calls `doJdbcWork`, `createSQLQuery` or
  the deprecated string-constraint methods on `main`; hitorro-spring-boot only calls `createQuery`, which is unchanged
  with security off.
- `filtered(...)` and `bindSecurity(...)` are deprecated: `createQuery` does both.

## Release notes (4.2.0)

- **Stricter at runtime:** `doJdbcWork` and `createSQLQuery` throw `SecurityException` unless the session is a
  system session (internal to hitorro-basedms), also when security is off.
- `createQuery(...)` is realm-filtered when security is on: rows the principal may not read are dropped, and
  set-operation or unanalysable HQL from a non-administrator throws. `createUnsecuredQuery` is internal-only. With
  security off nothing changes.
- `ApiToken`: a plain query on tokens is administrator-only with security on. `findByRawToken` works on any session
  (authentication); `forUser` and `findByPrefix` need the owner, an administrator or a system session.
- Deprecated: `getObjects(Class, String, ...)`, `getObject(Class, String, ...)`, `getSingleObject(Class, String, ...)`,
  `filtered` and `bindSecurity`. Use `findAll` / `findOne` / `findFirst` with named parameters.
