import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * No range check that adds an offset and a length: the sum of two Ints overflows, and the check lets the range through.
 * `rangeFits(offset, length, limit)` (BoundsChecks.kt) is the one form, in the production source of every published module. A loop's own
 * condition (`while (i + 8 <= end)`) is not a check of what a caller gave and is not flagged. What is left is listed in
 * scripts/range-allowlist.txt, one line per file: `file|count|reason`. A file may hold at most `count` hits and fewer fails too, so
 * the list only shrinks; a line without a reason fails.
 *
 *   java scripts/RangeCheck.java --selftest
 *   java scripts/RangeCheck.java .
 */
public class RangeCheck {
    static final String ALLOWLIST = "scripts/range-allowlist.txt";

    record Finding(String file, int line, String text) {
        @Override
        public String toString() {
            return file + ":" + line + ": an offset plus a length in a comparison, use rangeFits: " + text.strip();
        }
    }

    static final String OFFSET = "(?:\\w+\\.)*\\w*(?:[oO]ffset|[iI]ndex|[sS]tart|[fF]rom|[pP]osition(?:\\(\\))?|\\bat|\\bto|\\bpos)\\b(?:\\(\\))?";
    static final String LENGTH = "(?:\\w+\\.)*\\w*(?:[lL]ength|\\blen|[cC]ount|[nN]eeded|[wW]idth|[sS]ize|SIZE_BYTES|[bB]ytes|remaining)\\b(?:\\(\\))?";
    static final String SUM = "(?:" + OFFSET + "\\s*\\+\\s*" + LENGTH + "|" + LENGTH + "\\s*\\+\\s*" + OFFSET + ")(?![\\w(\\[.])";
    static final Pattern SUM_IN_A_CHECK = Pattern.compile(SUM + "\\s*\\)?\\s*[<>]|[<>]=?\\s*\\(?" + SUM);
    static final Pattern LOOP = Pattern.compile("\\bwhile\\s*\\(");

    public static void main(String[] args) throws IOException {
        String root = null;
        boolean selftest = false;
        for (String arg : args) {
            if (arg.equals("--selftest")) selftest = true;
            else root = arg;
        }
        if (selftest) System.exit(selfTest() == 0 ? 0 : 1);
        if (root == null) {
            System.err.println("usage: RangeCheck <repository root> | --selftest");
            System.exit(2);
        }
        List<String> problems = check(Path.of(root));
        problems.forEach(System.err::println);
        if (!problems.isEmpty()) System.exit(1);
        System.out.println("RangeCheck: 0 problems");
    }

    /** A module publishes when its build applies a publishing plugin. */
    static boolean published(Path module) throws IOException {
        Path build = module.resolve("build.gradle.kts");
        if (!Files.isRegularFile(build)) return false;
        String text = Files.readString(build);
        return text.contains("maven.publish") || text.contains("mavenPublish") || text.contains("vanniktech") || text.contains("publishing");
    }

    /** Production sets: `src/<x>Main`; not tests, benchmarks or generated code. */
    static boolean productionSource(Path root, Path file) {
        String path = root.relativize(file).toString().replace('\\', '/');
        if (!path.endsWith(".kt") || path.contains("/build/")) return false;
        String[] parts = path.split("/");
        return parts.length > 3 && parts[1].equals("src") && parts[2].endsWith("Main");
    }

    static List<String> check(Path root) throws IOException {
        List<String> problems = new ArrayList<>();
        Map<String, Integer> allowed = new LinkedHashMap<>();
        Path list = root.resolve(ALLOWLIST);
        if (Files.isRegularFile(list)) {
            int n = 0;
            for (String line : Files.readAllLines(list)) {
                n++;
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] parts = line.split("\\|", 3);
                if (parts.length < 3 || parts[2].isBlank() || !parts[1].strip().matches("\\d+")) {
                    problems.add(ALLOWLIST + ":" + n + ": an entry needs file|count|reason, with a written reason: " + line);
                } else {
                    allowed.put(parts[0].strip(), Integer.parseInt(parts[1].strip()));
                }
            }
        }
        Map<String, List<Finding>> byFile = new TreeMap<>();
        int scanned = 0;
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path module : dirs.filter(Files::isDirectory).sorted().toList()) {
                if (!published(module)) continue;
                try (Stream<Path> walk = Files.walk(module)) {
                    for (Path file : walk.filter(p -> productionSource(root, p)).sorted().toList()) {
                        scanned++;
                        String path = root.relativize(file).toString().replace('\\', '/');
                        List<Finding> hits = scan(path, Files.readString(file));
                        if (!hits.isEmpty()) byFile.put(path, hits);
                    }
                }
            }
        }
        if (scanned == 0) {
            problems.add("RangeCheck found no production source under " + root + "; refusing to pass an empty scan");
            return problems;
        }
        for (var entry : byFile.entrySet()) {
            Integer count = allowed.get(entry.getKey());
            List<Finding> hits = entry.getValue();
            if (count == null) {
                hits.forEach(h -> problems.add(h + "  (new: remove it, or list the file in " + ALLOWLIST + " with a reason)"));
            } else if (hits.size() > count) {
                hits.subList(count, hits.size()).forEach(h -> problems.add(h + "  (over the allow-listed " + count + " in this file)"));
            } else if (hits.size() < count) {
                problems.add(ALLOWLIST + ": stale: " + entry.getKey() + " has " + hits.size() + " hits, the list says " + count + "; lower it");
            }
        }
        for (String file : allowed.keySet()) {
            if (!byFile.containsKey(file)) problems.add(ALLOWLIST + ": stale: " + file + " has no hit any more; delete the line");
        }
        return problems;
    }

    /** Source with comments and string contents blanked, line structure kept. */
    static String strip(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        int n = s.length();
        while (i < n) {
            if (s.startsWith("//", i)) {
                while (i < n && s.charAt(i) != '\n') i++;
            } else if (s.startsWith("/*", i)) {
                int depth = 0;
                while (i < n) {
                    if (s.startsWith("/*", i)) {
                        depth++;
                        i += 2;
                    } else if (s.startsWith("*/", i)) {
                        depth--;
                        i += 2;
                        if (depth == 0) break;
                    } else {
                        if (s.charAt(i) == '\n') out.append('\n');
                        i++;
                    }
                }
            } else if (s.startsWith("\"\"\"", i)) {
                i += 3;
                while (i < n && !s.startsWith("\"\"\"", i)) {
                    if (s.charAt(i) == '\n') out.append('\n');
                    i++;
                }
                i += 3;
            } else if (s.charAt(i) == '"') {
                out.append("\"\"");
                i++;
                while (i < n && s.charAt(i) != '"' && s.charAt(i) != '\n') i += s.charAt(i) == '\\' ? 2 : 1;
                i++;
            } else {
                out.append(s.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    static List<Finding> scan(String path, String source) {
        List<Finding> out = new ArrayList<>();
        String[] raw = source.split("\n", -1);
        String[] code = strip(source).split("\n", -1);
        for (int i = 0; i < code.length && i < raw.length; i++) {
            if (!LOOP.matcher(code[i]).find() && SUM_IN_A_CHECK.matcher(code[i]).find()) out.add(new Finding(path, i + 1, raw[i]));
        }
        return out;
    }

    static int selfTest() throws IOException {
        int failures = 0;
        String[] planted = {
            "require(offset >= 0 && length >= 0 && offset + length <= limit)\n", "if (index + needed > limit()) throw X()\n",
            "if (limit() < offset + size) throw X()\n", "if (position() + length > limit()) throw X()\n",
            "if (chunk.remaining() >= offset + Long.SIZE_BYTES && ok) {\n", "if (start + len > sig.size) return null\n",
            "if (length + offset > end) return\n", "check(b.position() + b.remaining() <= max)\n"};
        for (String one : planted) {
            if (scan("a/src/jvmMain/A.kt", one).size() != 1) {
                System.err.println("SELFTEST: missed " + one);
                failures++;
            }
        }
        String[] clean = {
            "require(rangeFits(offset, length, limit()))\n", "if (offset > limit - length) throw X()\n", "while (offset + Long.SIZE_BYTES <= end) {\n",
            "// if (offset + length > limit)\n", "val end = offset + length\n", "val x = \"offset + length > limit\"\n",
            "for (i in offset until offset + length) {\n", "val at: List<Int> = offset + 1\n"};
        for (String one : clean) {
            if (!scan("a/src/jvmMain/A.kt", one).isEmpty()) {
                System.err.println("SELFTEST: flagged " + one);
                failures++;
            }
        }
        if (failures == 0) System.out.println("RangeCheck selftest: " + planted.length + " planted caught, " + clean.length + " clean pass");
        return failures;
    }
}
