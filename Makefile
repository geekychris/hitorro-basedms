# CI entry point. Jenkins' generic pr-check job runs `make ci` when this target exists; its controller has a JDK but
# no Maven, so the script-only Maven wrapper (./mvnw, checksum-pinned in .mvn/wrapper) fetches Maven there. Where
# Maven is installed (the SDLC sandbox, a dev machine) it is used as is. settings.xml only adds the public
# hitorro-maven repository (no credentials). The Testcontainers (PostgreSQL/MySQL) tests skip without Docker.
MVN := $(shell command -v mvn 2>/dev/null || echo ./mvnw)
MAVEN_REPO ?= $(CURDIR)/.mvn-repo

.PHONY: ci verify
ci verify:
	$(MVN) -B -s settings.xml -Dmaven.repo.local="$(MAVEN_REPO)" verify
