import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * No unpaired surrogate is written into a string constant of a source set that compiles to Kotlin/JS or wasmJs. Kotlin/JS can write
 * such a constant out as "?" depending on the build's cache state, so a test then tests "?" without saying so. The same happens to
 * `"a" + 0xD800.toChar() + "b"`, a surrogate char literal joined to a string and a `const val` surrogate char, because the compiler
 * folds them into one constant. `Char(0xD800)` (the function) is not folded (checked on the generated JS), so `"a" + Char(0xD800)`
 * is fine; the safe forms are `charArrayOf('a', Char(0xD800), 'b').concatToString()` and `Char(0xD800).toString()`.
 * A proper pair ("\uD83D\uDE00"), and a surrogate char literal compared as a char, are fine.
 *
 * Same rule J as the socket repository's scripts/CoreDefaultsCheck.java (same scanner, same planted and clean cases).
 *
 *   java scripts/SurrogateLiteralCheck.java --selftest
 *   java scripts/SurrogateLiteralCheck.java .
 */
public class SurrogateLiteralCheck {
    record Finding(String file, int line, String rule, String text) {
        @Override
        public String toString() {
            return file + ":" + line + ": " + rule + ": " + text.strip();
        }
    }

    public static void main(String[] args) throws IOException {
        String root = null;
        boolean selftest = false;
        for (String arg : args) {
            if (arg.equals("--selftest")) selftest = true;
            else root = arg;
        }
        if (selftest) System.exit(selfTestSurrogate() == 0 ? 0 : 1);
        if (root == null) {
            System.err.println("usage: SurrogateLiteralCheck <repository root> | --selftest");
            System.exit(2);
        }
        List<Finding> findings = surrogateFindings(Path.of(root));
        findings.forEach(System.err::println);
        if (!findings.isEmpty()) System.exit(1);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // J: no unpaired surrogate is written into a string constant of a source that compiles to Kotlin/JS or wasmJs.
    // ------------------------------------------------------------------------------------------------------------------

    static final String SURROGATE_SAFE = "build it at run time: charArrayOf('a', Char(0xD800), 'b').concatToString() or Char(0xD800).toString()";

    /** `0xD800.toChar()`: the compiler folds it into a neighbouring string constant. */
    static final Pattern SURROGATE_TO_CHAR = Pattern.compile("0[xX][dD][89a-fA-F][0-9a-fA-F]{2}\\s*\\.\\s*toChar\\s*\\(\\s*\\)");

    /** A constant that holds a surrogate char: `"a" + CONST` is folded like a literal. */
    static final Pattern SURROGATE_CONST = Pattern.compile(
        "\\bconst\\s+val\\s+\\w+\\s*(?::\\s*Char\\s*)?=\\s*(?:Char\\s*\\(\\s*0[xX][dD][89a-fA-F][0-9a-fA-F]{2}\\s*\\)|'\\\\u[dD][89a-fA-F][0-9a-fA-F]{2}')");

    /** The source sets that feed a Kotlin/JS or wasmJs compilation: the common ones and the JS-side ones. */
    static boolean inSurrogateScope(String path) {
        if (!path.endsWith(".kt") || path.contains("/build/") || path.startsWith(".")) return false;
        String[] parts = path.split("/");
        for (int i = 0; i + 1 < parts.length; i++) {
            if (!parts[i].equals("src")) continue;
            String set = parts[i + 1];
            return set.equals("commonMain") || set.equals("commonTest") || set.startsWith("js") || set.startsWith("wasmJs")
                || set.startsWith("web") || set.startsWith("nonJvm");
        }
        return false;
    }

    static boolean isHex4(String s, int at) {
        if (at + 4 > s.length()) return false;
        for (int i = at; i < at + 4; i++) if (Character.digit(s.charAt(i), 16) < 0) return false;
        return true;
    }

    /** The code of the `\\uXXXX` escape at [at], or -1. */
    static int unicodeEscapeAt(String s, int at) {
        if (at + 6 > s.length() || s.charAt(at) != '\\' || s.charAt(at + 1) != 'u' || !isHex4(s, at + 2)) return -1;
        return Integer.parseInt(s.substring(at + 2, at + 6), 16);
    }

    static boolean highSurrogate(int c) {
        return c >= 0xD800 && c <= 0xDBFF;
    }

    static boolean lowSurrogate(int c) {
        return c >= 0xDC00 && c <= 0xDFFF;
    }

    /** One finding: a line and what is wrong with it. */
    static List<Finding> ruleSurrogate(String path, String source) {
        List<Finding> out = new ArrayList<>();
        if (!inSurrogateScope(path)) return out;
        String s = source;
        int line = 1;
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') {
                line++;
                i++;
            } else if (s.startsWith("//", i)) {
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
                        if (s.charAt(i) == '\n') line++;
                        i++;
                    }
                }
            } else if (s.startsWith("\"\"\"", i)) {
                i += 3;
                while (i < n && !s.startsWith("\"\"\"", i)) {
                    if (s.charAt(i) == '\n') line++;
                    i++;
                }
                i += 3;
                while (i < n && s.charAt(i) == '"') i++; // a raw string may end in extra quotes
            } else if (c == '"') {
                i++;
                while (i < n && s.charAt(i) != '"' && s.charAt(i) != '\n') {
                    if (s.charAt(i) == '\\') {
                        int code = unicodeEscapeAt(s, i);
                        if (code >= 0xD800 && code <= 0xDFFF) {
                            boolean paired = highSurrogate(code) && lowSurrogate(unicodeEscapeAt(s, i + 6));
                            if (paired) {
                                i += 12;
                                continue;
                            }
                            out.add(new Finding(path, line, "J", "unpaired surrogate escape " + s.substring(i, i + 6)
                                + " in a string: Kotlin/JS can write it out as \"?\" and the test then tests \"?\"; " + SURROGATE_SAFE));
                        }
                        i += code >= 0 ? 6 : 2;
                    } else {
                        if (s.charAt(i) == '0' && (i == 0 || !Character.isJavaIdentifierPart(s.charAt(i - 1)))) {
                            Matcher m = SURROGATE_TO_CHAR.matcher(s).region(i, n);
                            if (m.lookingAt()) {
                                out.add(new Finding(path, line, "J", m.group().replaceAll("\\s+", "") + " in a string template is folded into the string; " + SURROGATE_SAFE));
                            }
                        }
                        i++;
                    }
                }
                if (i < n && s.charAt(i) == '"') i++;
            } else if (c == '\'') {
                int end = i + 1;
                while (end < n && s.charAt(end) != '\'' && s.charAt(end) != '\n') end += s.charAt(end) == '\\' ? 2 : 1;
                int code = unicodeEscapeAt(s, i + 1);
                if (code >= 0xD800 && code <= 0xDFFF && end < n && end == i + 7) {
                    int before = i - 1;
                    while (before >= 0 && (s.charAt(before) == ' ' || s.charAt(before) == '\t')) before--;
                    int after = end + 1;
                    while (after < n && (s.charAt(after) == ' ' || s.charAt(after) == '\t')) after++;
                    boolean joined = (before >= 0 && s.charAt(before) == '+') || (after < n && s.charAt(after) == '+')
                        || s.startsWith(".toString", after);
                    if (joined) {
                        out.add(new Finding(path, line, "J", "surrogate char literal " + s.substring(i, end + 1)
                            + " joined into a string: the compiler folds it into one constant; " + SURROGATE_SAFE));
                    }
                }
                i = Math.min(end + 1, n);
            } else {
                if (c == '0' && (i == 0 || !Character.isJavaIdentifierPart(s.charAt(i - 1)))) {
                    Matcher m = SURROGATE_TO_CHAR.matcher(s).region(i, n);
                    if (m.lookingAt()) {
                        out.add(new Finding(path, line, "J", m.group().replaceAll("\\s+", "") + " is folded into the string it is joined to; " + SURROGATE_SAFE));
                    }
                } else if (c == 'c' && s.startsWith("const", i) && (i == 0 || !Character.isJavaIdentifierPart(s.charAt(i - 1)))) {
                    Matcher m = SURROGATE_CONST.matcher(s).region(i, n);
                    if (m.lookingAt()) {
                        out.add(new Finding(path, line, "J", "a constant surrogate char is folded into the strings it is joined to; " + SURROGATE_SAFE));
                    }
                }
                i++;
            }
        }
        return out;
    }

    static Map<String, String> surrogatePlanted() {
        String t = "tcp/src/commonTest/kotlin/com/ditchoom/tcp/A.kt";
        Map<String, String> planted = new LinkedHashMap<>();
        planted.put("val s = \"a\\uD800b\"", t);
        planted.put("val s = \"\\uDC00\"", t);
        planted.put("val r = Regex(\"[\\uD800-\\uDFFF]\")", "src/commonMain/kotlin/A.kt");
        planted.put("val s = \"\\uD83D\\u0041\"", "http3/src/jsTest/kotlin/A.kt");
        planted.put("val s = \"a\" + 0xD800.toChar() + \"b\"", t);
        planted.put("val s = \"${0xdc00.toChar()}x\"", "x/src/wasmJsTest/kotlin/A.kt");
        planted.put("val s = \"a\" + '\\uD800'", t);
        planted.put("val s = '\\uDC00'.toString()", t);
        planted.put("const val HIGH = Char(0xD800)", t);
        planted.put("const val HIGH: Char = '\\uD83D'", t);
        planted.put("val s = \"\"\"\nclean\n\"\"\"\nval t = \"x\\uD800\"", t);
        return planted;
    }

    static Map<String, String> surrogateClean() {
        String t = "tcp/src/commonTest/kotlin/com/ditchoom/tcp/A.kt";
        Map<String, String> clean = new LinkedHashMap<>();
        clean.put("val s = \"\\uD83D\\uDE00\"", t);
        clean.put("val s = \"😀 \\u00e9 \\uFFFD\"", t);
        clean.put("val s = charArrayOf('a', Char(0xD800), 'b').concatToString()", t);
        clean.put("val s = Char(0xD800).toString()", t);
        clean.put("val s = \"a\" + Char(0xD800) + \"b\"", t); // Char(Int) is a call, not folded (checked on the generated JS)
        clean.put("val bad = text.any { it == '\\uD800' || it in '\\uDC00'..'\\uDFFF' }", t);
        clean.put("val s = listOf('\\uD800', '\\uDC00')", t);
        clean.put("val high = 0xD800\nval ok = c in 0xD800..0xDBFF", t);
        clean.put("val c = (0xD800 + (cp shr 10)).toChar()", t);
        clean.put("// \"a\\uD800b\" and 0xD800.toChar()\n/* \"\\uDC00\" */", t);
        clean.put("val s = \"\"\"\\uD800\"\"\"", t); // a raw string has no escapes
        clean.put("val s = \"\\\\uD800\"", t);
        clean.put("val s = \"\\uD800\"", "tcp/src/jvmTest/kotlin/A.kt"); // not compiled to JS
        clean.put("val s = \"\\uD800\" // a second JVM-only file", "buffer-pool/src/jvmTest/kotlin/B.kt");
        return clean;
    }

    /** J's planted and clean cases. */
    static int selfTestSurrogate() {
        int failures = 0;
        Map<String, String> planted = surrogatePlanted();
        for (var entry : planted.entrySet()) {
            if (ruleSurrogate(entry.getValue(), entry.getKey() + "\n").isEmpty()) {
                System.err.println("SELFTEST: a planted J case was not caught: " + entry.getValue() + "\n" + entry.getKey());
                failures++;
            }
        }
        Map<String, String> clean = surrogateClean();
        for (var entry : clean.entrySet()) {
            List<Finding> found = ruleSurrogate(entry.getValue(), entry.getKey() + "\n");
            if (!found.isEmpty()) {
                System.err.println("SELFTEST: a clean J case was flagged: " + found);
                failures++;
            }
        }
        if (failures == 0) System.out.println("  rule J: planted " + planted.size() + "/" + planted.size() + ", clean " + clean.size() + "/" + clean.size());
        return failures;
    }

    /** J over every source set that feeds a JS or wasmJs compilation, in the root module and every module under [root]. */
    static List<Finding> surrogateFindings(Path root) throws IOException {
        List<Path> tops = new ArrayList<>();
        tops.add(root.resolve("src"));
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) {
                if (!module.getFileName().toString().startsWith(".")) tops.add(module.resolve("src"));
            }
        }
        List<Finding> hits = new ArrayList<>();
        int scanned = 0;
        for (Path top : tops) {
            if (!Files.isDirectory(top)) continue;
            try (Stream<Path> walk = Files.walk(top)) {
                for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                    String path = root.relativize(file).toString().replace('\\', '/');
                    if (!inSurrogateScope(path)) continue;
                    scanned++;
                    hits.addAll(ruleSurrogate(path, Files.readString(file)));
                }
            }
        }
        if (scanned == 0) {
            System.err.println("rule J found no JS-side source under " + root + "; refusing to pass an empty scan");
            System.exit(1);
        }
        System.out.println("  rule J: " + scanned + " sources that compile to Kotlin/JS or wasmJs, " + hits.size() + " violations");
        return hits;
    }
}
