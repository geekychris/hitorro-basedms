# ADR 0001: DMS security and REST API

Status: accepted (phase 1: HITORRO-74; query-path enforcement: HITORRO-80)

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
5. **API tokens.** `ApiToken` has no realm, so the realm predicate does not apply to it, and the post-filter lets any
   named principal through: without a further check any signed-in user could read every user's tokens. Lookups by raw
   token or prefix are for system sessions (authentication looks a token up before it knows the caller), and
   `forUser` is for the owner, an administrator or a system session. An anonymous principal still gets nothing from a
   plain query on tokens.

### Why a scanner and not Hibernate's parser

Hibernate's HQL AST (SQM) is an internal API that changes between releases, and a rewrite through it would tie the
library to one Hibernate version. `HqlClauses` stays a small tokenizer (comments, single/double/backtick quotes,
parentheses) and fails closed on what it does not understand; `HqlClausesTest` covers subqueries, `union`, quoted
keywords, comments and nested parentheses. A Hibernate `@Filter` on `VersionableObject` would enforce the predicate for
every query including joins and subqueries and is the recommended follow-up, together with per-object ACLs
(HITORRO-75).

### Known limits

- The predicate is added to the root entity only. Entities reached by a join or a second root are covered by the result
  post-filter, so a row is never returned, but an aggregate over a joined entity (`count`) or a subquery in a
  `where` condition can still observe rows the principal cannot read.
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
- Callers that need raw SQL must switch to a system session (breaking change, hence 5.0.0).

## Consequences

- Version 5.0.0: with security on, `createQuery` is filtered and some HQL throws; `doJdbcWork` and `createSQLQuery`
  throw on non-system sessions in every mode; `ApiToken` lookups need a system session or the owner.
- `filtered(...)` and `bindSecurity(...)` are deprecated: `createQuery` does both.
- Other consumers of `hitorro-basedms` (outside `hitorro-spring-boot`, which only calls `createQuery(String)`) must
  be checked for `doJdbcWork`, `createSQLQuery` and `ApiToken` use before they upgrade.

## Release notes (5.0.0)

- **Breaking at runtime:** `doJdbcWork` and `createSQLQuery` throw `SecurityException` unless the session comes from
  `DMSSessionFactory.getSystemSession()`, also when security is off. Switch such callers to a system session.
- `createQuery(...)` is realm-filtered when security is on; non-admin set-operation or unanalysable HQL throws.
  `createUnsecuredQuery` is internal-only. With security off nothing changes.
- `ApiToken.findByRawToken` / `findByPrefix` need a system session; `ApiToken.forUser` needs the owner, an
  administrator or a system session.
- `getObjects(Class, String, ...)`, `getObject(Class, String, ...)`, `getSingleObject(Class, String, ...)`, `filtered`
  and `bindSecurity` are deprecated: use `findAll` / `findOne` / `findFirst` with named parameters.
