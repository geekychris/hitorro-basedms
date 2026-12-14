package com.hitorro.basedms;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards against HQL/SQL built from input by string formatting. It scans src/main/java and fails when
 * <ul>
 *   <li>a query method (createQuery, createSQLQuery, prepareStatement, getObjects, getSingleObject, getObject,
 *       getIteratorFromQuery*, getQuery*, executeQuery ...) is called with an argument that is built with Fmt.S,
 *       String.format, formatted() or '+' on something that is not a literal, or</li>
 *   <li>a string literal puts a format placeholder or a concatenation inside SQL quotes ({@code '%s'},
 *       {@code '" + x + "'}), which is how values get glued into a query.</li>
 * </ul>
 * Uses of a class name or another value that cannot come from input go in {@link #ALLOWED} with the reason.
 */
class NoStringBuiltQueriesTest {
    private static final Path MAIN = Path.of("src/main/java");

    private static final Pattern QUERY_CALL = Pattern.compile(
            "\\b(createQuery|createSQLQuery|createNativeQuery|prepareStatement|executeQuery|executeUpdate|getObjects|getSingleObject|"
                    + "getObject|getObjectElipses|getIteratorFromQuery|getIteratorFromQueryArgs|getQuery|getQueryWithAppend|"
                    + "createStatement|findAll|findOne|findFirst|createUnsecuredQuery)\\s*\\(");
    private static final Pattern SQL_WORD = Pattern.compile("(?i)\\b(select|from|where|and|or|set|values|like|in)\\b");
    /** a literal with SQL in it that opens a quote for a value: {@code name='%s'} or {@code name='" + x + "'} */
    private static final Pattern QUOTED_PLACEHOLDER = Pattern.compile("'%[sd]'|'$");

    /** file name -> fragments of source lines that are fine, with why */
    private static final List<String[]> ALLOWED = List.of(
            // the entity class name is not input
            new String[]{"DMSSession.java", "Fmt.S(\"from %s %s\", clazz.getCanonicalName(), query)"},
            new String[]{"DMSSession.java", "Fmt.S(\"from %s %s\", cls.getCanonicalName(), constraint)"},
            // findAll/findOne/findFirst: the entity class name is not input, and the constraint is validated to be
            // constant text with named parameters (no literal, quote, comment or semicolon)
            new String[]{"DMSSession.java", "Fmt.S(\"from %s %s\", clazz.getCanonicalName(), c)"},
            // the entity class name is not input; the constraint is a constant with bound parameters
            new String[]{"DumpContext.java", "Fmt.S(\"select guid from %s\", c.getCanonicalName())"},
            new String[]{"DumpContext.java", "Fmt.S(\"from %s\", c.getCanonicalName())"},
            // class names only
            new String[]{"GuidAccessor.java", "Fmt.S(SysForIdQuery, entityName, \"guid\")"},
            new String[]{"GuidAccessor.java", "Fmt.S(SysForIdRealmQuery, entityName, \"guid\")"},
            new String[]{"Container.java", "Fmt.S(\"from %s s join s.containers c where c.id = :id\""},
            // table name is validated against [A-Za-z_][A-Za-z0-9_.]* before it is used
            new String[]{"DMSSession.java", "Fmt.S(\"select count(*) from %s\", table)"},
            // a constant query text
            new String[]{"ContentTypeCache.java", "\"from \" + ContentType.class.getCanonicalName()"});

    private static boolean allowed(String file, String snippet) {
        String flat = snippet.replaceAll("\\s+", " ");
        for (String[] a : ALLOWED) {
            if (file.endsWith(a[0]) && flat.contains(a[1])) {
                return true;
            }
        }
        return false;
    }

    /** the text between the parenthesis that opens at index, honouring nesting and string literals */
    private static String arguments(String src, int open) {
        int depth = 0;
        boolean str = false;
        for (int i = open; i < src.length(); i++) {
            char c = src.charAt(i);
            if (str) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    str = false;
                }
                continue;
            }
            if (c == '"') {
                str = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return src.substring(open + 1, i);
                }
            }
        }
        return src.substring(open + 1);
    }

    /** start/end offsets of the string literals of Java source (a loop, not a regex: long literals overflow the regex stack) */
    private static List<int[]> literals(String src) {
        List<int[]> out = new ArrayList<>();
        for (int i = 0; i < src.length(); i++) {
            if (src.charAt(i) == '"') {
                int j = i + 1;
                while (j < src.length() && src.charAt(j) != '"') {
                    j += src.charAt(j) == '\\' ? 2 : 1;
                }
                out.add(new int[]{i, Math.min(j + 1, src.length())});
                i = j;
            }
        }
        return out;
    }

    private static String withoutLiterals(String src) {
        StringBuilder b = new StringBuilder();
        int last = 0;
        for (int[] l : literals(src)) {
            b.append(src, last, l[0]).append("\"\"");
            last = l[1];
        }
        return b.append(src.substring(Math.min(last, src.length()))).toString();
    }

    private static boolean built(String args) {
        String noLiterals = withoutLiterals(args);
        return args.contains("Fmt.S(") || args.contains("String.format(") || args.contains(".formatted(")
                || noLiterals.matches("(?s).*[^+]\\+[^+=].*") && !noLiterals.matches("(?s)\\s*\"\"\\s*");
    }

    @Test
    void noQueryIsBuiltFromFormattedStrings() throws IOException {
        List<String> problems = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String src = Files.readString(p);
                // drop comments, they may contain examples
                String code = src.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$", " ");
                Matcher m = QUERY_CALL.matcher(code);
                while (m.find()) {
                    String args = arguments(code, m.end() - 1);
                    if (built(args) && !allowed(p.toString(), args)) {
                        problems.add(p + ": " + m.group(1) + "(" + args.replaceAll("\\s+", " ").trim() + ")");
                    }
                }
                for (int[] lit : literals(code)) {
                    String text = code.substring(lit[0], lit[1]);
                    String inner = text.substring(1, text.length() - 1);
                    if (!SQL_WORD.matcher(inner).find() || !QUOTED_PLACEHOLDER.matcher(inner).find()) {
                        continue;
                    }
                    String before = code.substring(Math.max(0, lit[0] - 80), lit[0]);
                    // log messages quote values for readability; MysqlUtil validates what it puts in its SQL text
                    if (before.contains("Log.") || before.contains("log.") || p.toString().endsWith("MysqlUtil.java")) {
                        continue;
                    }
                    problems.add(p + ": value glued into SQL quotes: " + text);
                }
            }
        }
        assertTrue(problems.isEmpty(), "queries built from strings:\n" + String.join("\n", problems));
    }

    @Test
    void theScannerCatchesTheKnownBadForms() {
        assertTrue(built("Fmt.S(\"where fromGuid='%s'\", from)"));
        assertTrue(built("\"where name='\" + name + \"'\""));
        assertTrue(built("String.format(\"from %s\", x)"));
        assertTrue(!built("\"where name = :a\""));
        // the new query methods are scanned
        assertTrue(QUERY_CALL.matcher("session.findAll(X.class, Fmt.S(\"where a='%s'\", v), m)").find());
        assertTrue(QUERY_CALL.matcher("s.createUnsecuredQuery(q)").find());
        assertTrue(built("\"where name = \" + name"));
        assertEquals(1, literals("a(\"x\\\"y\") + b").size());
        assertTrue(QUOTED_PLACEHOLDER.matcher("where name='%s'").find());
        assertTrue(QUOTED_PLACEHOLDER.matcher("where name='").find());
        assertFalse(QUOTED_PLACEHOLDER.matcher("where name = :a").find());
    }
}
