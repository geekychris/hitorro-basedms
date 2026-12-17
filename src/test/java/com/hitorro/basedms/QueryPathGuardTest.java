package com.hitorro.basedms;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HITORRO-80: the APIs that bypass the session's security stay inside the core, and the string-constraint query
 * methods have no callers. A new use of {@code createUnsecuredQuery}, {@code doJdbcWork} or {@code createSQLQuery}
 * needs an entry in {@link #CORE} with the reason, which is what a reviewer looks at.
 */
class QueryPathGuardTest {
    private static final Path MAIN = Path.of("src/main/java");
    private static final Path TEST = Path.of("src/test/java");
    private static final Path SPRING_BOOT = Path.of("../hitorro-spring-boot");

    /** file name, reason, file name, reason, ... (Map.of stops at ten entries) */
    private static Map<String, String> pairs(String... kv) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    /** api -> (file name -> why it may call it) */
    private static final Map<String, Map<String, String>> CORE = Map.of(
            "createUnsecuredQuery", pairs(
                    "DMSSession.java", "defines it",
                    "QueueUtil.java", "the queue worker rewrites its own detached queue row by id; a merge would copy the Blob, which Postgres refuses in auto-commit",
                    "VersionableObject.java", "unlinkFromVersionTree must see every version that points at the one being deleted",
                    "ApiToken.java", "token lookups: by raw token (the credential itself) and, after an owner/admin check, by user or prefix",
                    "VersionTree.java", "version tree integrity: branch children and heads are read whatever the principal may see",
                    "LabelService.java", "label rows are bookkeeping of a version the caller was already allowed to change",
                    "AuditService.java", "the audit trail is listed after the BROWSE and view_audit checks of DMSSession.listAudit",
                    "AclService.java", "ACL templates are looked up by name for inheritance; the ACL rows are not protected data",
                    "Phase2Migration.java", "looks up the view_audit permission on a system session",
                    "CheckoutService.java", "the lock is taken and released by conditional updates of the lock columns",
                    "FolderService.java", "folder names are unique among all siblings, visible or not, and a rename rewrites every descendant path",
                    "ContainmentService.java", "containment rows and lock owners are structure bookkeeping, checked against the parent the caller may change",
                    "StructureResolver.java", "resolution reads every row and version so that the order is clear, then judges each node by the caller's level",
                    "AssemblyService.java", "assembly rows are read whole; each node is judged by the caller's level, and the delete guard must see every reference",
                    "LifecycleService.java", "lifecycle definitions are configuration, not protected data",
                    "SearchIndexer.java", "the search re-index reads every head version whatever the principal may see; searches re-check ACLs on the caller's session",
                    "FileReaper.java", "the reference check before a file is deleted must see every Content row whoever may read it, and the queue of files to delete is internal",
                    "OrphanSweep.java", "an admin-only sweep must see every Content row of a store and every store, and re-checks each file before deleting it"),
            "withoutAccessFilter", pairs(
                    "DMSSession.java", "defines it",
                    "VersionTree.java", "branch children are read whatever the principal may see",
                    "VersionableObject.java", "unlinkFromVersionTree must see every version of the tree",
                    "AclService.java", "owner lookup for a new object",
                    "ContainmentService.java", "structure edits and cycle checks follow every child, then check the caller's rights on what they touch",
                    "StructureResolver.java", "resolution walks every node, then judges each by the caller's level",
                    "AssemblyService.java", "the delete guard and unresolved nodes look at trees the caller may not see, and only count them",
                    "LifecycleService.java", "lifecycle definitions and states are read whatever the caller may see",
                    "LifecyclePredicates.java", "the criterion counts children the promoter may not see, and names only the visible ones"),
            "doJdbcWork", Map.of(
                    "DMSSession.java", "defines it (checks for a system session)",
                    "JDBCUtils.java", "opens a system session",
                    "PasswordMigration.java", "schema/data migration on a system session",
                    "Phase2Migration.java", "phase 2 data migration on a system session",
                    "FolderMigration.java", "phase 3 folder migration on a system session",
                    "FormatBackfillCommand.java", "operator command on a system session",
                    "AclBackfillCommand.java", "operator command on a system session"),
            "createSQLQuery", Map.of(
                    "DMSSession.java", "defines it (checks for a system session)",
                    "DumpWorkflowTranscodeQueue.java", "operator debug command, lists guids on a system session"),
            // a system session is full access: only these internal, non-request code paths may open one
            "getSystemSession", Map.ofEntries(
                    Map.entry("DMSSessionFactory.java", "defines it"),
                    Map.entry("ApiTokenCommand.java", "command line token administration"),
                    Map.entry("DumpWorkflowTranscodeQueue.java", "operator debug command"),
                    Map.entry("JDBCUtils.java", "internal JDBC helper"),
                    Map.entry("PasswordMigration.java", "schema/data migration"),
                    Map.entry("AuditQueue.java", "writes queued read-content audit events"),
                    Map.entry("RenditionService.java", "renditions are made and their status written by the system after a commit, and an on-demand request is queued as the system once the caller's READ was checked"),
                    Map.entry("FormatService.java", "the format registry is not protected data; an API session's realm filter hid it, so lookups that only need a name or a MIME type read it as the system"),
                    Map.entry("Phase2Migration.java", "phase 2 data migration"),
                    Map.entry("FolderMigration.java", "phase 3 folder migration"),
                    Map.entry("FormatBackfillCommand.java", "operator command that sets the format of contents"),
                    Map.entry("SearchIndexer.java", "post-commit and admin re-index read objects as the system; results are ACL-checked on the caller's session at query time"),
                    Map.entry("AclBackfillCommand.java", "operator command that gives objects without an ACL the default ACL"),
                    Map.entry("FileReaper.java", "removes the files of deleted rows after the commit, in a session of its own"),
                    Map.entry("RemoveOrphanedFiles.java", "operator command: a dry run of the admin orphan sweep")));

    /** deprecated since 4.2.0: the constraint is pasted into the query text */
    private static final List<Pattern> DEPRECATED = List.of(
            Pattern.compile("\\.(getObjects|getObject|getSingleObject)\\(\\s*[\\w.]+\\.class\\s*,"),
            Pattern.compile("\\.(getObjects|getSingleObject)\\(\\s*[A-Za-z_]\\w*\\s*,\\s*\""));
    /** a test that exercises the deprecated methods on purpose */
    private static final List<String> DEPRECATED_TESTS = List.of("DeprecatedStringConstraintTest.java", "QueryPathGuardTest.java");

    private static String code(Path p) throws IOException {
        // comments may mention the names
        return Files.readString(p).replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$", " ")
                .replaceAll("\"(\\\\.|[^\"\\\\\n])*\"", "\"\"");
    }

    private static List<Path> javaFiles(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(f -> f.toString().endsWith(".java")).toList();
        }
    }

    @Test
    void unsecuredAndRawApisOnlyInCore() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Path p : javaFiles(MAIN)) {
            String src = code(p);
            for (var api : CORE.entrySet()) {
                if (Pattern.compile("\\b" + api.getKey() + "\\s*\\(").matcher(src).find()
                        && !api.getValue().containsKey(p.getFileName().toString())) {
                    problems.add(p + " uses " + api.getKey() + ": add it to CORE with the reason, or use createQuery / a system session");
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void theAllowListHasNoStaleEntries() throws IOException {
        List<Path> files = javaFiles(MAIN);
        for (var api : CORE.entrySet()) {
            for (String file : api.getValue().keySet()) {
                boolean used = false;
                for (Path p : files) {
                    used |= p.getFileName().toString().equals(file)
                            && Pattern.compile("\\b" + api.getKey() + "\\s*\\(").matcher(code(p)).find();
                }
                assertTrue(used, file + " no longer uses " + api.getKey() + ", remove it from CORE");
            }
        }
    }

    @Test
    void deprecatedStringConstraintMethodsHaveNoCallers() throws IOException {
        List<String> problems = new ArrayList<>();
        List<Path> files = new ArrayList<>(javaFiles(MAIN));
        files.addAll(javaFiles(TEST));
        for (Path p : files) {
            String name = p.getFileName().toString();
            if (name.equals("DMSSession.java") || DEPRECATED_TESTS.contains(name)) {
                continue;
            }
            String src = code(p);
            for (Pattern d : DEPRECATED) {
                var m = d.matcher(src);
                while (m.find()) {
                    problems.add(p + ": " + m.group().strip() + " ... use findAll / findOne / findFirst with named parameters");
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void hitorroSpringBootDoesNotUseThem() throws IOException {
        Assumptions.assumeTrue(Files.isDirectory(SPRING_BOOT), "hitorro-spring-boot is not checked out next to this repository");
        List<String> problems = new ArrayList<>();
        for (Path p : javaFiles(SPRING_BOOT)) {
            String src = code(p);
            for (String api : CORE.keySet()) {
                if (Pattern.compile("\\b" + api + "\\s*\\(").matcher(src).find()) {
                    problems.add(p + " uses " + api);
                }
            }
            for (Pattern d : DEPRECATED) {
                if (d.matcher(src).find()) {
                    problems.add(p + " uses a deprecated string-constraint query method");
                }
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void theScannerRecognisesTheDeprecatedForms() {
        assertTrue(DEPRECATED.get(0).matcher("s.getObjects(Document.class, \"where a = :a\", l, x)").find());
        assertTrue(DEPRECATED.get(0).matcher("s.getObject(com.x.User.class, c, n)").find());
        assertTrue(DEPRECATED.get(1).matcher("s.getObjects(c, \"where id > 0\", es)").find());
        assertTrue(!DEPRECATED.get(1).matcher("s.getObjects(hql, mine)").find());
        assertTrue(!DEPRECATED.get(0).matcher("s.getObject(query, false, false, x)").find());
    }

    /** HITORRO-80: only authentication and the user-management command read the stored hash. */
    private static final java.util.Set<String> HASH_READERS = java.util.Set.of(
            "User.java", "UserManagerCommand.java", "BaseUserAuthMethod.java");

    @Test
    void onlyAuthenticationCodeCallsGetPasswordHash() throws java.io.IOException {
        List<String> problems = new java.util.ArrayList<>();
        try (java.util.stream.Stream<Path> files = java.nio.file.Files.walk(MAIN)) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.toString().endsWith(".java"))::iterator) {
                if (!HASH_READERS.contains(f.getFileName().toString())
                        && java.nio.file.Files.readString(f).contains("getPasswordHash(")) {
                    problems.add(f.toString());
                }
            }
        }
        assertEquals(List.of(), problems, "getPasswordHash is for authentication and user management only");
    }
}
