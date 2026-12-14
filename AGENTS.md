# AGENTS.md

## PostgreSQL tests without Docker

The `*PostgresTest` classes (and `PostgresTestDatabaseTest`) use the `PostgresTestDatabase` JUnit extension
(`src/test/java/com/hitorro/basedms/session/`):

| Environment | Behaviour |
|---|---|
| `TEST_DATABASE_URL` (or `DATABASE_URL_TEST`) set, e.g. `postgres://user:<password>@127.0.0.1:5432/test?sslmode=disable` | Uses that server, no Docker. Each test class gets a fresh database (schema if `CREATE DATABASE` is denied), dropped afterwards. Never skips; connection errors fail. |
| unset, Docker available | PostgreSQL Testcontainer (`postgres:17`), as before. |
| neither | Tests skip. With `REQUIRE_TEST_DATABASE=1` they fail instead. |

`cloudstack.build.yaml` declares `environment.capabilities: [postgres]`, so the SDLC sandbox and Jenkins export
`TEST_DATABASE_URL` for verify (docs/SDLC_WORKFLOWS.md, "The postgres capability"). Set `REQUIRE_TEST_DATABASE=1`
where a database must be present so a missing one is not mistaken for a pass.

The database user needs `CREATEDB`. MySQL tests remain Testcontainers-only and skip without Docker.
