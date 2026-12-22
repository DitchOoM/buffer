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
 * No reflection and no `sun.misc` in the production source of a published module. A version difference is a multi-release jar
 * tier (Java) or a `Build.VERSION.SDK_INT` branch with a direct call (Android); a class of our own is reached by a direct
 * reference, never by name; an Android-only question lives in the Android source set. What is left is listed in
 * scripts/reflection-allowlist.txt, one line per file: `file|count|reason`. A file may hold at most `count` hits and fewer fails
 * too, so the list only shrinks; a line without a reason fails.
 *
 * Reading a class loader's resource (`getResource`) is not reflection and is not flagged.
 *
 * Same rule as the socket repository's `Reflect` rule in scripts/CoreDefaultsCheck.java.
 *
 *   java scripts/ReflectionCheck.java --selftest
 *   java scripts/ReflectionCheck.java .
 */
public class ReflectionCheck {
    static final String ALLOWLIST = "scripts/reflection-allowlist.txt";

    record Finding(String file, int line, String text) {
        @Override
        public String toString() {
            return file + ":" + line + ": reflection or sun.misc in production source: " + text.strip();
        }
    }

    static final Pattern REFLECTION = Pattern.compile(
        "\\bClass\\s*\\.\\s*forName\\b|\\.\\s*(getDeclaredMethod|getDeclaredField|getDeclaredConstructor|getMethod|getField|getConstructor|getDeclaredMethods|getMethods)\\s*\\("
            + "|\\bjava\\.lang\\.reflect\\b|\\bServiceLoader\\b|\\bsun\\.misc\\b|\\.\\s*(isAccessible|setAccessible)\\b|\\bsetAccessible\\s*\\("
            + "|\\bAtomic(Integer|Long|Reference)FieldUpdater\\b|\\bMethodHandles\\s*\\.\\s*(lookup|privateLookup\\w*)\\b|\\bkotlin\\.reflect\\.full\\b"
            + "|\\bProxy\\s*\\.\\s*newProxyInstance\\b|\\.\\s*javaClass\\s*\\.\\s*(methods|declaredMethods|declaredFields)\\b");

    public static void main(String[] args) throws IOException {
        String root = null;
        boolean selftest = false;
        for (String arg : args) {
            if (arg.equals("--selftest")) selftest = true;
            else root = arg;
        }
        if (selftest) System.exit(selfTest() == 0 ? 0 : 1);
        if (root == null) {
            System.err.println("usage: ReflectionCheck <repository root> | --selftest");
            System.exit(2);
        }
        List<String> problems = check(Path.of(root));
        problems.forEach(System.err::println);
        if (!problems.isEmpty()) System.exit(1);
        System.out.println("ReflectionCheck: 0 problems");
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
            problems.add("ReflectionCheck found no production source under " + root + "; refusing to pass an empty scan");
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
            if (REFLECTION.matcher(code[i]).find()) out.add(new Finding(path, i + 1, raw[i]));
        }
        return out;
    }

    static int selfTest() throws IOException {
        int failures = 0;
        String[] planted = {
            "val m = Class.forName(\"x.Y\").getMethod(\"z\")\n", "val f = Unsafe::class.java.getDeclaredField(\"theUnsafe\")\n",
            "import sun.misc.Unsafe\n", "f.isAccessible = true\n", "import java.lang.reflect.Method\n", "val l = ServiceLoader.load(X::class.java)\n",
            "AtomicIntegerFieldUpdater.newUpdater(A::class.java, \"word\")\n", "val h = MethodHandles.lookup()\n"};
        for (String one : planted) {
            if (scan("a/src/jvmMain/A.kt", one).size() != 1) {
                System.err.println("SELFTEST: missed " + one);
                failures++;
            }
        }
        String[] clean = {
            "val s = Foo::class.java.classLoader?.getResourceAsStream(\"x\")\n", "// Class.forName(\"x\")\n", "/* sun.misc.Unsafe */ val a = 1\n",
            "val x = \"Class.forName\"\n", "val h = MethodHandles.dropArguments(a, 0)\n", "val m = MemorySegment.ofBuffer(b)\n"};
        for (String one : clean) {
            if (!scan("a/src/jvmMain/A.kt", one).isEmpty()) {
                System.err.println("SELFTEST: flagged " + one);
                failures++;
            }
        }
        if (failures == 0) System.out.println("ReflectionCheck selftest: " + planted.length + " planted caught, " + clean.length + " clean pass");
        return failures;
    }
}
