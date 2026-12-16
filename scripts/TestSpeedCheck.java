import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A gating test's outcome does not depend on machine speed: it asserts on no real time it measured, and on nothing a real sleep
 * was waited on to let happen. Use a clock the test drives and an order the test forces; a hang guard (`withTimeout`) is allowed.
 *
 * Copied from rule X of the socket repository's scripts/CoreDefaultsCheck.java (same patterns, same planted and clean cases)
 * without that file's other rules.
 *
 *   java scripts/TestSpeedCheck.java --selftest
 *   java scripts/TestSpeedCheck.java .                        (hits less scripts/test-speed-baseline.txt; stale entries fail too)
 *   java scripts/TestSpeedCheck.java --write-speed-baseline . (rewrite the baseline; it is meant only to shrink)
 *
 * What it cannot see: an exact count that depends on speed without a clock being read, a sleep not followed by an assertion
 * within two lines, and a time value that reaches an assertion through a call or a property.
 */
public class TestSpeedCheck {
    record Finding(String file, int line, String rule, String text) {}

    /** Modules that publish numbers and gate nothing. */
    static final Set<String> UNPUBLISHED = Set.of("buffer-1brc", "buffer-codec-bench", "buildSrc");

    public static void main(String[] args) throws IOException {
        String root = null;
        boolean selftest = false;
        for (String arg : args) {
            if (arg.equals("--selftest")) selftest = true;
            else if (arg.equals("--write-speed-baseline")) writeSpeedBaseline = true;
            else root = arg;
        }
        if (selftest) System.exit(selfTestSpeed() == 0 ? 0 : 1);
        if (root == null) {
            System.err.println("usage: TestSpeedCheck [--write-speed-baseline] <repository root> | --selftest");
            System.exit(2);
        }
        List<Finding> findings = speedFindings(Path.of(root));
        for (Finding f : findings) System.err.println(f.file() + ":" + f.line() + ": [" + f.rule() + "] " + f.text());
        if (!findings.isEmpty()) System.exit(1);
    }

    /** A reading of real time: a mark's elapsed time, a measured block, the system's counters. */
    static final Pattern REAL_TIME_READ = Pattern.compile(
        "\\belapsedNow\\s*\\(|\\bmeasureTime(?:dValue)?\\b|\\bnanoTime\\s*\\(|\\bcurrentTimeMillis\\s*\\(|\\bgetTimeMillis\\s*\\("
            + "|\\bperformance\\s*\\.\\s*now\\s*\\(");

    /** Measurement and benchmark classes by name: they publish numbers and gate nothing. */
    static final Pattern MEASURING_CLASS = Pattern.compile(".*(?:Bench|Measure|Comparison).*");

    /** A test that defines or builds a clock it drives: its time readings are its own. */
    static final Pattern CONTROLLED_CLOCK = Pattern.compile("\\bVirtualClock\\w*|\\bvirtualClocks\\b|\\bTestTimeSource\\b|:\\s*Clock\\s*\\{|\\bTestCoroutineScheduler\\b");

    /** An assertion call (a hang guard, `withTimeout`, is not one). */
    static final Pattern ASSERT_CALL = Pattern.compile("\\b(?:assert\\w*|check|require|expect\\w*)\\s*\\(");

    /** A real sleep; `delay` counts only in a file that runs on real time (see [REAL_RUNNER]). */
    static final Pattern REAL_SLEEP = Pattern.compile("\\bThread\\s*\\.\\s*sleep\\s*\\(|\\bTimeUnit\\s*\\.\\s*\\w+\\s*\\.\\s*sleep\\s*\\(|\\bdelay\\s*\\(");

    /** A line that is one sleep and nothing else (a trailing comment is already stripped). */
    static final Pattern BARE_SLEEP = Pattern.compile(
        "\\s*(?:kotlinx\\.coroutines\\.)?(?:Thread\\s*\\.\\s*sleep|TimeUnit\\s*\\.\\s*\\w+\\s*\\.\\s*sleep|delay)\\s*\\([^{}]*\\)\\s*");

    /** An exact assertion on what a sleep let happen (not "nothing happened", which a slow machine only makes truer). */
    static final Pattern EXACT_ASSERT = Pattern.compile("\\bassert(?:Equals|True|False|ContentEquals)\\s*\\(");

    /** A file whose `delay` is real time: it never runs under `runTest`'s virtual clock alone. */
    static final Pattern REAL_RUNNER = Pattern.compile(
        "\\brunBlocking\\b|\\brunTestNoTimeSkipping\\b|\\brecordedBlocking\\b|\\bDispatchers\\s*\\.\\s*(?:Default|IO)\\b|\\bThread\\s*\\(|\\bthread\\s*\\(");

    /** Test sources: every `*Test*` source set of a module (and a plain `test` one). */
    static boolean inSpeedScope(String path) {
        String[] parts = path.split("/");
        if (!path.endsWith(".kt") || UNPUBLISHED.contains(parts[0]) || parts[0].startsWith(".")) return false;
        if (parts.length < 4 || !parts[1].equals("src")) return false;
        String lower = parts[2].toLowerCase();
        if (lower.contains("benchmark") || lower.contains("jmh")) return false;
        return lower.contains("test");
    }

    /** [path]'s package and file name as `a.b.File`, for the build's class patterns. */
    static String classNameOf(String path) {
        String noExt = path.substring(0, path.length() - 3);
        int kotlin = noExt.lastIndexOf("/kotlin/");
        String rest = kotlin >= 0 ? noExt.substring(kotlin + "/kotlin/".length()) : noExt.substring(noExt.lastIndexOf('/') + 1);
        return rest.replace('/', '.');
    }

    /** The identifiers a real-time reading is assigned to, and what is computed from them. */
    static Set<String> timeNames(String[] code) {
        Set<String> names = new HashSet<>();
        Pattern assign = Pattern.compile("\\b(?:val|var)\\s+(\\w+)\\s*(?::[^=]+)?=(.*)");
        boolean grew = true;
        while (grew) {
            grew = false;
            for (String line : code) {
                Matcher m = assign.matcher(line);
                if (!m.find()) continue;
                String rhs = m.group(2);
                boolean timed = REAL_TIME_READ.matcher(rhs).find();
                // A duration made of a measured one: its unit conversion or arithmetic, not any call that is handed it.
                for (String known : names) {
                    String q = Pattern.quote(known);
                    if (!timed && Pattern.compile("\\b" + q + "\\s*(?:\\.\\s*(?:inWhole\\w+|toLong|toInt|toDouble)\\b|[-+*/])|[-+*/]\\s*" + q + "\\b").matcher(rhs).find()) timed = true;
                }
                if (timed && names.add(m.group(1))) grew = true;
            }
        }
        return names;
    }

    /** One assertion statement from line [from], as far as its parentheses reach (at most 8 lines). */
    static String statementAt(String[] code, int from, boolean collapse) {
        String text = statementAt(code, from);
        text = text.replaceAll("\\s+", " ").strip();
        return text.length() > 220 ? text.substring(0, 220) : text;
    }

    static String statementAt(String[] code, int from) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        boolean opened = false;
        for (int i = from; i < code.length && i < from + 8; i++) {
            sb.append(code[i]).append(' ');
            for (char c : code[i].toCharArray()) {
                if (c == '(') {
                    depth++;
                    opened = true;
                } else if (c == ')') depth--;
            }
            if (opened && depth <= 0) break;
        }
        return sb.toString();
    }

    /** Comments become blanks and string contents become nothing; line breaks are kept so line numbers hold. */
    static String strip(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            char next = i + 1 < n ? source.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                while (i < n && source.charAt(i) != '\n') i++;
            } else if (c == '/' && next == '*') {
                i += 2;
                while (i < n && !(source.charAt(i) == '*' && i + 1 < n && source.charAt(i + 1) == '/')) {
                    if (source.charAt(i) == '\n') out.append('\n');
                    i++;
                }
                i += 2;
            } else if (c == '"' && source.startsWith("\"\"\"", i)) {
                out.append("\"\"");
                i += 3;
                while (i < n && !source.startsWith("\"\"\"", i)) {
                    if (source.charAt(i) == '\n') out.append('\n');
                    i++;
                }
                i += 3;
            } else if (c == '"') {
                out.append("\"\"");
                i++;
                while (i < n && source.charAt(i) != '"' && source.charAt(i) != '\n') {
                    if (source.charAt(i) == '\\') i++;
                    i++;
                }
                // An unterminated string (a template's nested quote) stops at its line's end: the line break stays, so line numbers hold.
                if (i < n && source.charAt(i) == '"') i++;
            } else if (c == '\'' && i + 2 < n && (source.charAt(i + 2) == '\'' || source.charAt(i + 1) == '\\')) {
                out.append("' '");
                i += source.charAt(i + 1) == '\\' ? 4 : 3;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }



    /**
     * X: a gating test asserts on no real time it measured, and on nothing a real sleep was waited on to let happen; its outcome is
     * the same on a slow machine. Use a clock the test drives and an order the test forces. A hang guard (`withTimeout`) is allowed:
     * it stops a stuck test and no assertion reads how long anything took. What it cannot see: an exact count that depends on speed
     * without a clock being read (the placement test's old overrun count), a sleep not followed by an assertion within two lines,
     * and a time value that reaches an assertion through a call or a property.
     */
    static List<Finding> ruleSpeed(String path, String source) {
        List<Finding> out = new ArrayList<>();
        if (!inSpeedScope(path)) return out;
        String cls = classNameOf(path);
        if (MEASURING_CLASS.matcher(cls.substring(cls.lastIndexOf('.') + 1)).matches()) return out;
        String[] raw = source.split("\n", -1);
        String[] code = strip(source).split("\n", -1);
        // A file with a clock of its own that the test drives reads time it controls, not the machine's.
        if (CONTROLLED_CLOCK.matcher(String.join("\n", code)).find()) return out;
        Set<String> timed = timeNames(code);
        boolean realFile = REAL_RUNNER.matcher(String.join("\n", code)).find();
        for (int i = 0; i < code.length; i++) {
            String line = code[i];
            if (line.stripLeading().startsWith("import ")) continue;
            if (ASSERT_CALL.matcher(line).find()) {
                String statement = statementAt(code, i);
                boolean reads = REAL_TIME_READ.matcher(statement).find();
                for (String name : timed) if (!reads && Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(statement).find()) reads = true;
                if (reads) out.add(new Finding(path, i + 1, "X", statementAt(raw, i, true)));
                continue;
            }
            Matcher sleep = REAL_SLEEP.matcher(line);
            // A bare sleep statement orders two sides; a sleep inside a loop, a guard or a condition is a poll.
            if (BARE_SLEEP.matcher(line).matches() && sleep.find() && (realFile || !sleep.group().contains("delay"))
) {
                for (int j = i + 1; j < code.length && j <= i + 2; j++) {
                    if (EXACT_ASSERT.matcher(code[j]).find()) {
                        out.add(new Finding(path, i + 1, "X", raw[i].strip() + "  // then " + raw[j].strip()));
                        break;
                    }
                    if (REAL_SLEEP.matcher(code[j]).find()) break;
                }
            }
        }
        return out;
    }

    /** `--write-speed-baseline`: rewrite the baseline from today's hits (to be reviewed; it is meant only to shrink). */
    static boolean writeSpeedBaseline = false;

    static final String SPEED_BASELINE = "scripts/test-speed-baseline.txt";

    /** `file|source line` of a finding: the line number moves, the text does not. */
    static String baselineKey(Finding f) {
        return f.file() + "|" + f.text().strip();
    }

    /** Every hit of X in the repository, less the committed baseline; a baseline entry nothing matches is a finding too. */
    static List<Finding> speedFindings(Path root) throws IOException {
        List<Finding> hits = new ArrayList<>();
        List<Path> tops = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) tops.add(module.resolve("src"));
        }
        int scanned = 0;
        for (Path top : tops) {
            if (!Files.isDirectory(top)) continue;
            try (Stream<Path> walk = Files.walk(top)) {
                for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                    String path = root.relativize(file).toString().replace('\\', '/');
                    if (path.contains("/build/") || !inSpeedScope(path)) continue;
                    scanned++;
                    hits.addAll(ruleSpeed(path, Files.readString(file)));
                }
            }
        }
        if (scanned == 0) {
            System.err.println("TestSpeedCheck: test speed found no test source under " + root + "; refusing to pass an empty scan");
            System.exit(1);
        }
        Map<String, Integer> allowed = new LinkedHashMap<>();
        Path baseline = root.resolve(SPEED_BASELINE);
        if (writeSpeedBaseline) {
            List<String> lines = new ArrayList<>();
            lines.add("# Hits of test speed (scripts/TestSpeedCheck.java) that existed when it was added: a gating test that asserts on real time it");
            lines.add("# measured, or on what a real sleep waited for. New hits fail; an entry nothing matches fails too, so this list only shrinks.");
            lines.add("# Format: file|statement. Fix the test (a clock it drives, an order it forces), then delete its line.");
            hits.stream().map(TestSpeedCheck::baselineKey).sorted().forEach(lines::add);
            Files.write(baseline, lines);
            System.out.println("TestSpeedCheck: wrote " + hits.size() + " test speed entries to " + SPEED_BASELINE);
            System.exit(0);
        }
        if (Files.isRegularFile(baseline)) {
            for (String entry : Files.readAllLines(baseline)) {
                if (entry.isBlank() || entry.startsWith("#")) continue;
                allowed.merge(entry.strip(), 1, Integer::sum);
            }
        }
        int baselined = 0;
        List<Finding> out = new ArrayList<>();
        for (Finding f : hits) {
            Integer left = allowed.get(baselineKey(f));
            if (left != null && left > 0) {
                allowed.put(baselineKey(f), left - 1);
                baselined++;
            } else {
                out.add(new Finding(f.file(), f.line(), "X", "new: " + f.text().strip() + "  (a test must not depend on machine speed: drive a clock, force the order)"));
            }
        }
        for (var entry : allowed.entrySet()) {
            if (entry.getValue() > 0) {
                out.add(new Finding(SPEED_BASELINE, 0, "X", "stale baseline entry, remove it: " + entry.getKey() + (entry.getValue() > 1 ? " (x" + entry.getValue() + ")" : "")));
            }
        }
        System.out.println("  test speed: " + scanned + " test sources, " + baselined + " baselined hits (the list only shrinks), " + out.size() + " new or stale");
        return out;
    }

    /** X's planted and clean cases. */
    static int selfTestSpeed() {
        int failures = 0;
        String test = "buffer-pool/src/commonTest/kotlin/com/ditchoom/pool/A.kt";
        Map<String, String> planted = new LinkedHashMap<>();
        planted.put("assertTrue(mark.elapsedNow() < 50.milliseconds)", test);
        planted.put("val took = measureTime { work() }\nassertTrue(took < 1.seconds)", test);
        planted.put("val t0 = System.nanoTime()\nwork()\nval ms = (System.nanoTime() - t0) / 1_000_000\nassertTrue(ms < 200)", "buffer/src/jvmTest/kotlin/B.kt");
        planted.put("val ran = since.elapsedNow()\nassertEquals(\n    2,\n    ran.inWholeSeconds,\n)", "buffer/src/androidInstrumentedTest/kotlin/C.kt");
        planted.put("Thread.sleep(100)\nassertEquals(3, count)", "buffer/src/jvmCommonTest/kotlin/D.kt");
        planted.put("runBlocking {\n    delay(100)\n    assertEquals(3, count)\n}", test);
        for (var entry : planted.entrySet()) {
            if (ruleSpeed(entry.getValue(), entry.getKey() + "\n").isEmpty()) {
                System.err.println("SELFTEST: a planted X case was not caught: " + entry.getValue() + "\n" + entry.getKey());
                failures++;
            }
        }
        Map<String, String> clean = new LinkedHashMap<>();
        // A hang guard stops a stuck test; nothing reads how long anything took.
        clean.put("class Steps : Clock {\n}\nassertEquals(5.seconds, mark.elapsedNow())", test);
        clean.put("withTimeout(10.seconds) { done.await() }\nassertEquals(3, count)", test);
        clean.put("val began = markNow()\nwork()\nassertEquals(3, count) // the mark is not asserted on", test);
        // Virtual time: runTest's delay is the scheduler's, so the order is the test's.
        clean.put("runTest {\n    delay(100)\n    assertEquals(3, count)\n}", test);
        // A message that names the time is not an assertion on it.
        clean.put("val took = measureTime { work() }\nassertEquals(3, count, \"took $took\")", test);
        clean.put("Thread.sleep(100)\nwork()\nwork()\nassertEquals(3, count)", test);
        clean.put("assertTrue(mark.elapsedNow() < 50.milliseconds) // unpublished", "buffer-codec-bench/src/jvmTest/kotlin/Bench.kt");
        clean.put("assertTrue(mark.elapsedNow() < 50.milliseconds) // jmh", "buffer/src/jvmBenchmark/kotlin/Bench.kt");
        clean.put("assertTrue(mark.elapsedNow() < 50.milliseconds) // main", "buffer/src/commonMain/kotlin/NotATest.kt");
        for (var entry : clean.entrySet()) {
            List<Finding> found = ruleSpeed(entry.getValue(), entry.getKey() + "\n");
            if (!found.isEmpty()) {
                System.err.println("SELFTEST: a clean X case was flagged: " + found);
                failures++;
            }
        }
        if (failures == 0) System.out.println("  rule X: planted " + planted.size() + "/" + planted.size() + ", clean " + clean.size() + "/" + clean.size());
        return failures;
    }
}
