import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.HashMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * No range decided by a sum or a product of Ints: it overflows, and the check lets the range through. `rangeFits(offset, length, limit)`
 * (BoundsChecks.kt) is the one form for a range, `limit - pos < 4` the one for what is left, in the production source of every published
 * module, Kotlin and Java. It goes by form, whatever the names are: a sum or a product (`+`, `*`, `shl`, `.plus(`, `.times(`) as an operand of
 * `<`, `>`, `<=`, `>=` or `in`, or as an argument of `setLimit`, `position`, `limit`, `minOf` and their like, or given to a name that then meets one of
 * these. Not flagged: a loop's own condition (`while (i + 8 <= end)`), which is no check of what a caller gave; constants alone; a mask; a sum
 * widened to a Long; `==`, which holds for a wrapped sum only when the size wrapped too. What is left is listed in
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
            return file + ":" + line + ": a sum or a product decides a range, use rangeFits: " + text.strip();
        }
    }

    /** A token of Kotlin or Java: a number or a name, an operator, or one other character. */
    static final Pattern TOKEN = Pattern.compile("[0-9][\\w.]*[\\w]|\\w+|->|\\.\\.<|\\.\\.|\\?:|&&|\\|\\||[<>=!]==|[<>=!]=|[+\\-*/%]=|\\+\\+|--|\\?\\.|::|\\S");
    static final Set<String> COMPARES = Set.of("<", ">", "<=", ">=", "in");
    static final Set<String> MOVES = Set.of("setLimit", "position", "limit", "checkIndex", "checkBounds", "coerceAtMost", "coerceIn", "minOf", "min");
    static final Set<String> ENDS = Set.of("&&", "||", ",", ";", "{", "}", "=", "+=", "-=", "*=", "/=", "?:", "->", "return", "if", "while", "for", "when",
        "else", "val", "var", "is", "throw", "to", "and", "or", "until", "downTo", "step", "?", ":", "<", ">", "<=", ">=", "==", "!=", "in", "===", "!==");
    static final Pattern CONSTANT = Pattern.compile("[0-9][\\w.]*|[A-Z][A-Z0-9_]*|[A-Z]\\w*");

    record Token(String text, int line, boolean spaced) {}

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
        if (!(path.endsWith(".kt") || path.endsWith(".java")) || path.contains("/build/")) return false;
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

    static List<Token> tokens(String code) {
        List<Token> out = new ArrayList<>();
        String[] lines = code.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith("import ") || lines[i].startsWith("package ")) continue;
            Matcher m = TOKEN.matcher(lines[i]);
            while (m.find()) {
                boolean before = m.start() == 0 || Character.isWhitespace(lines[i].charAt(m.start() - 1));
                boolean after = m.end() == lines[i].length() || Character.isWhitespace(lines[i].charAt(m.end()));
                out.add(new Token(m.group(), i, before && after));
            }
        }
        return out;
    }

    /** `<` and `>` compare only with a space on each side, which ktlint keeps; without one they hold type arguments. */
    static boolean compares(List<Token> t, int i) {
        String s = t.get(i).text();
        return COMPARES.contains(s) && (t.get(i).spaced() || !(s.equals("<") || s.equals(">")));
    }

    static boolean opens(String s) {
        return s.equals("(") || s.equals("[");
    }

    static boolean closes(String s) {
        return s.equals(")") || s.equals("]");
    }

    static boolean ends(List<Token> t, int i) {
        String s = t.get(i).text();
        return ENDS.contains(s) && (!(s.equals("<") || s.equals(">")) || t.get(i).spaced());
    }

    /** The operand that ends before [at] (step -1) or starts after it (step 1): up to an operator that binds weaker, or its bracket. */
    static int[] operand(List<Token> t, int at, int step) {
        int depth = 0;
        int i = at + step;
        for (; i >= 0 && i < t.size(); i += step) {
            String s = t.get(i).text();
            if (step > 0 ? opens(s) : closes(s)) depth++;
            else if (step > 0 ? closes(s) : opens(s)) {
                if (depth-- == 0) break;
            } else if (depth == 0 && ends(t, i)) break;
            else if (depth == 0 && (step < 0 || i != at + 1) && newStatement(t, step > 0 ? i : i + 1)) break;
        }
        return step > 0 ? new int[] {at + 1, i} : new int[] {i + 1, at};
    }

    /** Whether token [i] begins a line that does not carry on the one before it. */
    static boolean newStatement(List<Token> t, int i) {
        if (i <= 0 || i >= t.size() || t.get(i).line() == t.get(i - 1).line()) return false;
        String s = t.get(i).text();
        String before = t.get(i - 1).text();
        return !Set.of(".", "?.", "+", "-", "*", "/", ")").contains(s) && !Set.of("+", "-", "*", "/", "(", ".", "%").contains(before);
    }

    static boolean value(String s) {
        return s.matches("\\w+") || closes(s);
    }

    /**
     * Whether the tokens hold a sum or a product that can leave the range of an Int. One in an argument or an index of its own (`f(a + b)`,
     * `x[a + 1]`) is that call's to check; one of constants alone, or widened to a Long first, cannot overflow.
     */
    static boolean grows(List<Token> t, int from, int to) {
        boolean sum = false;
        boolean variable = false;
        for (int i = from; i < to; i++) {
            String s = t.get(i).text();
            if (s.equals("toLong") || s.equals("toULong") || s.matches("[0-9_]+L")) return false;
            if (s.equals("long") && i > from && t.get(i - 1).text().equals("(")) return false;
            if (opens(s) && i > from && t.get(i - 1).text().matches("\\w+|\\)")) {
                String callee = t.get(i - 1).text();
                int end = close(t, i, to);
                if (callee.equals("plus") || callee.equals("times")) sum = true;
                i = end;
                continue;
            }
            // `(x and MASK)` is as small as its mask.
            if (s.equals("(")) {
                int end = close(t, i, to);
                if (masked(t, i + 1, end)) {
                    i = end;
                    continue;
                }
            }
            if ((s.equals("+") || s.equals("*") || s.equals("shl")) && i > from && value(t.get(i - 1).text())) sum = true;
            if (s.matches("[a-z_]\\w*") && !s.equals("shl")) variable = true;
        }
        return sum && variable;
    }

    static boolean masked(List<Token> t, int from, int to) {
        int depth = 0;
        for (int i = from; i < to; i++) {
            String s = t.get(i).text();
            if (opens(s)) depth++;
            else if (closes(s)) depth--;
            else if (depth == 0 && s.equals("and") && i + 2 == to && CONSTANT.matcher(t.get(i + 1).text()).matches()) return true;
            else if (depth == 0 && s.equals("and") && i + 4 == to && t.get(i + 2).text().equals(".")) return true;
        }
        return false;
    }

    static int close(List<Token> t, int open, int to) {
        int depth = 0;
        for (int i = open; i < to; i++) {
            if (opens(t.get(i).text())) depth++;
            else if (closes(t.get(i).text()) && --depth == 0) return i;
        }
        return to;
    }

    static List<Finding> scan(String path, String source) {
        String[] raw = source.split("\n", -1);
        List<Token> t = tokens(strip(source));
        TreeSet<Integer> lines = new TreeSet<>();
        Map<String, Integer> grown = new HashMap<>();
        int loopEnd = -1;
        for (int i = 0; i < t.size(); i++) {
            String s = t.get(i).text();
            if (s.equals("fun")) grown.clear();
            if (s.equals("while") && i + 1 < t.size() && t.get(i + 1).text().equals("(")) loopEnd = close(t, i + 1, t.size());
            // A name given a sum carries it to the check that reads the name.
            if ((s.equals("val") || s.equals("var") || s.equals("int")) && i + 2 < t.size()) {
                int eq = i + 2;
                if (t.get(eq).text().equals(":") && eq + 2 < t.size()) eq += 2;
                if (t.get(eq).text().equals("=")) {
                    int[] value = operand(t, eq, 1);
                    grown.remove(t.get(i + 1).text());
                    if (grows(t, value[0], value[1])) grown.put(t.get(i + 1).text(), t.get(i).line());
                }
            }
            if (i < loopEnd) continue;
            if (compares(t, i)) {
                int[] left = operand(t, i, -1);
                int[] right = operand(t, i, 1);
                if (s.equals("in")) {
                    int open = left[0] - 1;
                    if (open > 0 && t.get(open).text().equals("(") && t.get(open - 1).text().equals("for")) continue;
                }
                for (int[] side : List.of(left, right)) {
                    if (grows(t, side[0], side[1])) lines.add(t.get(i).line());
                    for (int k = side[0]; k < side[1]; k++) carried(t, k, grown, lines);
                }
            }
            if (MOVES.contains(s) && i + 1 < t.size() && t.get(i + 1).text().equals("(") && !(i > 0 && t.get(i - 1).text().equals("fun"))) {
                int end = close(t, i + 1, t.size());
                if (grows(t, i + 2, end)) lines.add(t.get(i).line());
                for (int k = i + 2; k < end; k++) carried(t, k, grown, lines);
            }
        }
        List<Finding> out = new ArrayList<>();
        for (int line : lines) out.add(new Finding(path, line + 1, raw[line]));
        return out;
    }

    static void carried(List<Token> t, int k, Map<String, Integer> grown, Set<Integer> lines) {
        Integer line = grown.get(t.get(k).text());
        if (line != null && !t.get(k - 1).text().equals(".")) lines.add(line);
    }

    static int selfTest() throws IOException {
        int failures = 0;
        String[] planted = {
            "require(offset >= 0 && length >= 0 && offset + length <= limit)\n", "if (index + needed > limit()) throw X()\n",
            "if (limit() < offset + size) throw X()\n", "if (position() + length > limit()) throw X()\n",
            "if (chunk.remaining() >= offset + Long.SIZE_BYTES && ok) {\n", "if (start + len > sig.size) return null\n",
            "if (length + offset > end) return\n", "check(b.position() + b.remaining() <= max)\n",
            // A name that carries the sum, and every other way to write one.
            "val end = offset + length\nif (end > limit) throw X()\n", "if (offset + length - 1 >= limit) throw X()\n",
            "require(off + n <= cap)\n", "if (p + n > limit) throw X()\n", "if (pos + 4 > limit) throw X()\n",
            "if (positionValue + needed > limitValue) throw X()\n", "if (readPosition + bytesRequested > writePosition) throw X()\n",
            "if (offset + size * count > limit) throw X()\n", "if (offset.plus(length) > limit) throw X()\n",
            "check(offset + length in 0..limit)\n", "while (more()) { if (a + b > c) throw X() }\n",
            "if (count * width > dest.remaining()) throw X()\n", "if (count.times(8) > cap) throw X()\n", "if (n shl 2 > cap) throw X()\n",
            "if (\n    offset + length >\n    limit\n) throw X()\n", "input.setLimit(position + offset + length)\n",
            "buffer.position(at + n)\n", "val end: Int = a + b\ninput.setLimit(end)\n", "val n = minOf(size * 2, cap)\n",
            "int end = off + len;\nif (end > cap) throw new X();\n"};
        for (String one : planted) {
            if (scan("a/src/jvmMain/A.kt", one).size() != 1) {
                System.err.println("SELFTEST: missed " + one);
                failures++;
            }
        }
        String[] clean = {
            "require(rangeFits(offset, length, limit()))\n", "if (offset > limit - length) throw X()\n", "while (offset + Long.SIZE_BYTES <= end) {\n",
            "// if (offset + length > limit)\n", "val end = offset + length\n", "val x = \"offset + length > limit\"\n",
            "for (i in offset until offset + length) {\n", "val at: List<Int> = offset + 1\n", "if (limit - pos < 4) throw X()\n",
            "if (a.toLong() + b > limit) throw X()\n", "if (HEADER + TAG > cap) throw X()\n", "if (get(i + 1) > 0x7F) return\n",
            "val shift = (i and 7) * 8\nif (shift > 0) go()\n", "fun a() { val end = x + y }\nfun b(end: Int) { if (end > 3) go() }\n",
            "if (size == a + b) return\n", "val m = Map<Int, Long>()\nval s = a + b\n"};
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
