import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * What a stream gives out is freed, in this library and in what it teaches. Four rules, all by form:
 *
 * 1. Production source (every module's main source sets, the text that the code generator writes included) frees a `ReadBuffer` with
 *    `freeIfNeeded()`, not through a cast to `PlatformBuffer`.
 * 2. A `StreamProcessor` that a function of production source makes for itself is released there.
 * 3. A Kotlin sample in the docs, the READMEs, CLAUDE.md, the release notes or KDoc that takes a buffer with `.readBuffer(` or `.peekBuffer(` frees as
 *    many as it takes (`freeIfNeeded()`, `freeAll()`), returns it to its caller, or uses the scoped form. A comment frees nothing.
 * 4. An `onOutput = { ... }` in such a sample, or in a KDoc sample that names no language, owns its chunk: it frees it, or collects it with `+=`.
 *
 *   java scripts/ResultsFreedCheck.java --selftest
 *   java scripts/ResultsFreedCheck.java .
 */
public class ResultsFreedCheck {
    record Finding(String file, int line, String text) {
        @Override
        public String toString() {
            return file + ":" + line + ": " + text;
        }
    }

    static final Pattern FREED_BY_CAST = Pattern.compile("\\bas\\?\\s*(?:PlatformBuffer|%T)\\s*\\)\\s*\\?\\.\\s*(?:let\\s*\\{[^}]*)?(?:freeNativeMemory|close)\\b"
        + "|\\bis\\s+PlatformBuffer\\s*(?:\\)|->)\\s*\\{?\\s*[\\w.]+\\.freeNativeMemory\\b"
        + "|\\bva[lr]\\s+(\\w+)\\s*=[^\\n]*\\bas\\?\\s*PlatformBuffer\\s*[\\n;](?s:.{0,2000}?)\\b\\1\\??\\.(?:let\\s*\\{[^}]*)?(?:freeNativeMemory|close)\\b");
    /** A processor in a local of a function: its line is indented twice, and names no visibility. */
    static final Pattern OWN_PROCESSOR = Pattern.compile("(?m)^ {4,}val\\s+(\\w+)\\s*=\\s*(?:Suspending)?StreamProcessor\\s*\\.\\s*(?:create|builder)\\(");
    static final Pattern TAKEN = Pattern.compile("\\.(?:readBuffer|peekBuffer)\\(");
    static final Pattern FREED = Pattern.compile("\\bfreeIfNeeded\\(\\)|\\bfreeAll\\(\\)");
    static final Pattern ON_OUTPUT = Pattern.compile("\\bonOutput\\s*=\\s*\\{");
    static final Pattern KEPT_OR_FREED = Pattern.compile(FREED.pattern() + "|\\+=");
    /** The taking line gives the buffer to the caller of the sample's function. */
    static final Pattern HANDED_ON = Pattern.compile("^\\s*(?:\\*\\s*)?(?:return\\b|(?:\\w+\\s+)*fun\\b.*=).*\\.(?:readBuffer|peekBuffer)\\(");
    static final Pattern FENCE = Pattern.compile("^(\\s*(?:\\*\\s?)?\\s*)```(\\w*).*$");

    static List<Finding> casts(String path, String source) {
        List<Finding> out = new ArrayList<>();
        Matcher m = FREED_BY_CAST.matcher(source);
        while (m.find()) out.add(new Finding(path, lineOf(source, m.start()), "use freeIfNeeded()"));
        return out;
    }

    static List<Finding> processors(String path, String source) {
        List<Finding> out = new ArrayList<>();
        Matcher m = OWN_PROCESSOR.matcher(source);
        while (m.find()) {
            if (!Pattern.compile("\\b" + m.group(1) + "\\.release\\(\\)").matcher(source.substring(m.end())).find()) {
                out.add(new Finding(path, lineOf(source, m.start(1)), m.group(1) + " is made here, release it in a finally"));
            }
        }
        return out;
    }

    static int lineOf(String source, int at) {
        return (int) source.substring(0, at).chars().filter(c -> c == '\n').count() + 1;
    }

    static List<Finding> samples(String path, String source) {
        List<Finding> out = new ArrayList<>();
        String[] lines = source.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            Matcher open = FENCE.matcher(lines[i]);
            if (!open.matches()) continue;
            int end = i + 1;
            while (end < lines.length && !FENCE.matcher(lines[end]).matches()) end++;
            if (open.group(2).equals("kotlin")) {
                int taken = 0;
                int freed = 0;
                int first = 0;
                for (int k = i + 1; k < end; k++) {
                    String code = withoutComments(lines[k]);
                    if (HANDED_ON.matcher(code).find()) continue;
                    Matcher take = TAKEN.matcher(code);
                    while (take.find()) {
                        if (taken == 0) first = k + 1;
                        taken++;
                    }
                    Matcher free = FREED.matcher(code);
                    while (free.find()) freed++;
                }
                if (taken > freed) out.add(new Finding(path, first, "this sample takes " + taken + " buffer(s) and frees " + freed));
            }
            if (open.group(2).equals("kotlin") || open.group(2).isEmpty()) out.addAll(chunks(path, lines, i + 1, end));
            i = end;
        }
        return out;
    }

    /** Each `onOutput` lambda of the sample in lines [from, end) that neither frees its chunk nor collects it. */
    static List<Finding> chunks(String path, String[] lines, int from, int end) {
        List<Finding> out = new ArrayList<>();
        StringBuilder code = new StringBuilder();
        for (int k = from; k < end; k++) code.append(withoutComments(lines[k])).append('\n');
        Matcher m = ON_OUTPUT.matcher(code);
        while (m.find()) {
            int close = m.end();
            for (int depth = 1; close < code.length() && depth > 0; close++) {
                if (code.charAt(close) == '{') depth++;
                if (code.charAt(close) == '}') depth--;
            }
            if (!KEPT_OR_FREED.matcher(code.substring(m.end(), close)).find()) {
                out.add(new Finding(path, from + lineOf(code.toString(), m.start()), "this onOutput owns its chunk, free it in a finally"));
            }
        }
        return out;
    }

    /** The code of one line: `//` to its end, and a comment that begins and ends on it or is all of it, are gone. */
    static String withoutComments(String line) {
        String code = line.replaceAll("/\\*.*?\\*/", "");
        int end = code.indexOf("//");
        if (end >= 0) code = code.substring(0, end);
        int open = code.indexOf("/*");
        return open >= 0 ? code.substring(0, open) : code;
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 1 && args[0].equals("--selftest")) System.exit(selfTest() == 0 ? 0 : 1);
        if (args.length != 1) {
            System.err.println("usage: ResultsFreedCheck <repository root> | --selftest");
            System.exit(2);
        }
        Path root = Path.of(args[0]);
        List<Finding> found = new ArrayList<>();
        for (Path file : files(root)) {
            String path = root.relativize(file).toString();
            String source = Files.readString(file);
            if (path.endsWith(".kt") && isMain(path)) {
                found.addAll(casts(path, source));
                found.addAll(processors(path, source));
            }
            if (path.endsWith(".md") || isMain(path)) found.addAll(samples(path, source));
        }
        found.forEach(System.out::println);
        System.out.println("ResultsFreedCheck: " + found.size() + " problems");
        System.exit(found.isEmpty() ? 0 : 1);
    }

    static boolean isMain(String path) {
        return path.matches("[^/]+/src/(?:\\w*Main|main)/.*\\.kt");
    }

    static List<Path> files(Path root) throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.sorted().toList()) {
                String name = module.getFileName().toString();
                if (name.endsWith(".md")) out.add(module);
                Path tree = name.equals("docs") ? module.resolve("docs") : name.equals(".claude") ? module : module.resolve("src");
                Path readme = module.resolve("README.md");
                if (Files.isRegularFile(readme)) out.add(readme);
                if (!Files.isDirectory(tree)) continue;
                try (Stream<Path> walk = name.equals(".claude") ? Files.list(tree) : Files.walk(tree)) {
                    walk.filter(p -> Files.isRegularFile(p) && (p.toString().endsWith(".md") || p.toString().endsWith(".kt"))).sorted().forEach(out::add);
                }
            }
        }
        return out;
    }

    static int selfTest() {
        int failures = 0;
        String[] casts = {
            "(view as? PlatformBuffer)?.freeNativeMemory()",
            "(view as? PlatformBuffer)\n    ?.freeNativeMemory()",
            "if (view is PlatformBuffer) view.freeNativeMemory()",
            "if (view is PlatformBuffer) {\n    view.freeNativeMemory()\n}",
            ".addStatement(\"(__view as? %T)?.freeNativeMemory()\", PLATFORM_BUFFER_CN)",
            "when (view) {\n    is PlatformBuffer -> view.freeNativeMemory()\n    else -> Unit\n}",
            "val memory = view as? PlatformBuffer\nuse(memory)\nmemory?.freeNativeMemory()",
            "val memory = view as? PlatformBuffer\nif (memory != null) memory.freeNativeMemory()",
        };
        for (String one : casts) if (casts("a", one).size() != 1) failures += fail("missed", one);
        String[] noCasts = {"view.freeIfNeeded()", "buffer.freeNativeMemory()", "(buffer as? PlatformBuffer)?.capacity",
            "val memory = view as? PlatformBuffer\nsize = memory?.capacity\nother.freeNativeMemory()"};
        for (String one : noCasts) if (!casts("a", one).isEmpty()) failures += fail("flagged", one);
        String made = "fun f(pool: BufferPool): ReadBuffer {\n    val processor = StreamProcessor.create(pool)\n    return processor.readBuffer(1)";
        if (processors("a", made + "\n}").size() != 1) failures += fail("missed", made);
        if (!processors("a", made + ".also { processor.release() }\n}").isEmpty()) failures += fail("flagged", made);
        String[] kept = {
            "```kotlin\nval p = stream.readBuffer(4) // never freed\n```",
            "```kotlin\n/** The caller frees it. */\nval p = stream.readBuffer(4)\n```",
            " * ```kotlin\n * val p = stream.readBuffer(4) /* p.freeIfNeeded() */\n * ```",
            "```kotlin\nval p = stream.readBuffer(4)\nhandle(p)\n```",
            " * ```kotlin\n * val p = stream.readBuffer(4)\n * ```",
            "```kotlin\nval a = s.readBuffer(1)\nval b = s.readBuffer(1)\na.freeIfNeeded()\n```",
            "```kotlin\nval a = s.peekBuffer(0, 1)\n```\na.freeIfNeeded()",
            "```kotlin\nz.use(onOutput = { send(it) }) { compress -> compress(a); a.freeIfNeeded() }\n```",
            " * ```\n * z.use(\n *     onOutput = { chunk ->\n *         send(chunk) // chunk.freeIfNeeded()\n *     },\n * ) { compress -> compress(a) }\n * ```",
        };
        for (String one : kept) if (samples("a", one).size() != 1) failures += fail("missed", one);
        String[] given = {
            "```kotlin\nval p = stream.readBuffer(4)\ntry { handle(p) } finally { p.freeIfNeeded() }\n```",
            "```kotlin\nstream.readBufferScoped(4) { handle(this) }\n```",
            "```kotlin\nfun next() = stream.readBuffer(4)\n```",
            "```kotlin\nfun next(): ReadBuffer {\n    return stream.readBuffer(4)\n}\n```",
            "```text\nstream.readBuffer(4)\n```",
            "`stream.readBuffer(4)` in a sentence",
            "```kotlin\nz.use(onOutput = { try { send(it) } finally { it.freeIfNeeded() } }) { compress -> compress(a) }\n```",
            " * ```\n * z.use(onOutput = { output += it }) { compress -> compress(a) }\n * ```",
        };
        for (String one : given) if (!samples("a", one).isEmpty()) failures += fail("flagged", one);
        if (failures == 0) {
            System.out.println("ResultsFreedCheck selftest: " + (casts.length + 1 + kept.length) + " planted caught, " + (noCasts.length + 1 + given.length) + " clean pass");
        }
        return failures;
    }

    static int fail(String what, String one) {
        System.err.println("SELFTEST: " + what + " " + one);
        return 1;
    }
}
