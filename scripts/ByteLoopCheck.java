import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * No loop in production code that moves one buffer byte a turn (rule B of the socket project's CoreDefaultsCheck, here for the library
 * itself). A loop is `for (x in ..)`, `while (..)`, `do { .. } while`, `repeat(n)` or `(a until b).forEach`; it moves one byte a turn when its
 * head or body reads or writes a single octet of a buffer: `readByte()`, `writeByte(`, `peekByte(`, `byteAt(`, `getUnchecked(`, `x[i].toInt()`,
 * and `x[i]`, `x.get(i)` or `x.set(i, octet)` of an `x` that the file declares as a buffer. What does not run once a turn, or moves more than
 * an octet, is no such access: `x.set(i, source, from, length)`, `x.set(i, word.toInt())`, what a `return` gives (the loop ends there), and
 * the accessor a bulk call is given (`getByte = { x.get(it) }`). The library has the bulk call for
 * most of these (`write(source, offset, length)`, `moveWithin`, `indexOf`, `mismatch`, `regionEquals`, `hashRange`, `validateUtf8`, word
 * reads). A loop that must go one byte at a time (a state machine, a tail of fewer than a word) says why on its own line or the line above:
 * `// per-byte: <reason>`. A loop bounded by a literal of 16 or less is a few bytes by construction and is not a finding. What is left is
 * listed in scripts/byte-loop-allowlist.txt, one line per file: `file|count|reason`. A file may hold at most `count` hits and fewer fails
 * too, so the list only shrinks; a line without a reason fails.
 *
 *   java scripts/ByteLoopCheck.java --selftest
 *   java scripts/ByteLoopCheck.java .
 */
public class ByteLoopCheck {
    static final String ALLOWLIST = "scripts/byte-loop-allowlist.txt";

    record Finding(String file, int line, String text) {
        @Override
        public String toString() {
            return file + ":" + line + ": one buffer byte a turn: use the buffer's bulk call, or say why on this line or the one above with `// per-byte: <reason>`: " + text.strip();
        }
    }

    static final Pattern LOOP_HEAD = Pattern.compile("(?:^|[;{]|->|\\belse\\b)\\s*(?:\\w+@\\s*)?(for\\s*\\(.*\\bin\\b|while\\s*\\(|repeat\\s*\\(|do\\b)"
        + "|(?:\\([^()]*(?:\\([^()]*\\)[^()]*)*(?:\\buntil\\b|\\.\\.|\\bdownTo\\b).*\\)|\\bindices)\\s*\\.forEach\\s*[{(]");
    static final Pattern BYTE_ACCESS = Pattern.compile(
        "\\.(readByte|readUnsignedByte|readUByte|writeByte|writeUByte|peekByte|byteAt|getUnchecked|putByte)\\s*\\("
            + "|\\w\\s*\\[[^\\]\\[]+\\]\\s*\\.to(Int|UInt|Byte|Char)\\(\\)");
    /** `x: ReadBuffer`, `val x = factory.allocate(`: the names of a file that are a buffer. */
    static final Pattern BUFFER_NAME = Pattern.compile("\\b(\\w+)\\s*:\\s*(?:\\w+\\.)*\\w*Buffer\\b(?!\\s*[.<])"
        + "|\\bva[lr]\\s+(\\w+)\\s*=\\s*[^\\n]*\\.(?:allocate|wrap|slice|readBuffer|acquire|acquireRaw|toReadBuffer)\\([^\\n]*\\)\\s*(?:\\n|$)");
    static final Pattern SMALL_BOUND = Pattern.compile("(?:\\buntil\\s+|\\.\\.\\s*|\\brepeat\\s*\\(\\s*|\\bdownTo\\s+)(\\d+)\\b");
    static final Pattern PER_BYTE_REASON = Pattern.compile("//\\s*per-byte:\\s*\\S");

    public static void main(String[] args) throws IOException {
        String root = null;
        boolean selftest = false;
        for (String arg : args) {
            if (arg.equals("--selftest")) selftest = true;
            else root = arg;
        }
        if (selftest) System.exit(selfTest() == 0 ? 0 : 1);
        if (root == null) {
            System.err.println("usage: ByteLoopCheck <repository root> | --selftest");
            System.exit(2);
        }
        List<String> problems = check(Path.of(root));
        problems.forEach(System.err::println);
        if (!problems.isEmpty()) System.exit(1);
        System.out.println("ByteLoopCheck: 0 problems");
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
            problems.add("ByteLoopCheck found no production source under " + root + "; refusing to pass an empty scan");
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

    /** Accessors handed to a bulk call, and what a `return` gives: neither runs once a turn. */
    static final Pattern NOT_A_TURN = Pattern.compile("(?m)^\\s*\\w+\\s*=\\s*\\{[^{}\\n]*\\},?\\s*$|\\breturn\\b[^\\n}]*");
    static final Pattern WORD_VALUE = Pattern.compile("\\.to(?:Int|Long|Short|UInt|ULong|UShort)\\(\\)\\s*$|\\.reverseBytes\\(\\)\\s*$");

    /** Whether the loop text [body] reads or writes one octet a turn. */
    static boolean movesAByte(String body, Pattern indexed) {
        String turn = NOT_A_TURN.matcher(body).replaceAll("");
        if (BYTE_ACCESS.matcher(turn).find()) return true;
        Matcher m = indexed.matcher(turn);
        while (m.find()) if (!setsMoreThanAByte(turn, m)) return true;
        return false;
    }

    /** `x.set(index, source, from, length)`, or `x.set(index, value)` whose value is converted to a word. */
    static boolean setsMoreThanAByte(String text, Matcher access) {
        if (!access.group().replaceAll("\\s", "").endsWith(".set(")) return false;
        int depth = 0;
        int from = access.end();
        List<String> args = new ArrayList<>();
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ')' && depth == 0 || c == ',' && depth == 0) {
                args.add(text.substring(from, i));
                from = i + 1;
                if (c == ')') break;
            } else if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
        }
        return args.size() > 2 && !args.get(2).isBlank() || args.size() >= 2 && WORD_VALUE.matcher(args.get(1)).find();
    }

    /** One octet by index of a name that [stripped] declares as a buffer. */
    static Pattern indexedBuffer(String stripped) {
        TreeSet<String> names = new TreeSet<>();
        Matcher m = BUFFER_NAME.matcher(stripped);
        while (m.find()) names.add(m.group(1) != null ? m.group(1) : m.group(2));
        if (names.isEmpty()) return Pattern.compile("(?!)");
        return Pattern.compile("(?<![\\w.])(?:this\\.)?(?:" + String.join("|", names) + ")(?:!!)?\\s*(?:\\[|\\.(?:get|set)\\s*\\()");
    }

    static List<Finding> scan(String path, String source) {
        List<Finding> out = new ArrayList<>();
        String[] raw = source.split("\n", -1);
        String stripped = strip(source);
        String[] code = stripped.split("\n", -1);
        Pattern indexed = indexedBuffer(stripped);
        for (int i = 0; i < code.length && i < raw.length; i++) {
            if (!LOOP_HEAD.matcher(code[i]).find()) continue;
            // The loop's text: its head line and, when the head opens a block, the braces' contents; a braceless loop is its head line and
            // the one after it when the head ends at the closing parenthesis.
            StringBuilder body = new StringBuilder(code[i]);
            if (code[i].contains("{")) {
                int depth = 0;
                for (int j = i; j < code.length && j < i + 80; j++) {
                    String line = code[j];
                    if (j > i) body.append('\n').append(line);
                    for (int k = 0; k < line.length(); k++) {
                        char c = line.charAt(k);
                        if (c == '{') depth++;
                        else if (c == '}') depth--;
                    }
                    if (depth <= 0) break;
                }
            } else if (code[i].stripTrailing().endsWith(")") && i + 1 < code.length) {
                body.append('\n').append(code[i + 1]);
            }
            if (!movesAByte(body.toString(), indexed)) continue;
            // An outer loop is judged by the loop inside it that moves the bytes.
            String inner = body.substring(code[i].length());
            boolean nested = false;
            for (String line : inner.split("\n")) if (LOOP_HEAD.matcher(line).find()) nested = true;
            if (nested) continue;
            Matcher bound = SMALL_BOUND.matcher(code[i]);
            boolean small = false;
            while (bound.find()) if (Integer.parseInt(bound.group(1)) <= 16) small = true;
            if (small && !code[i].contains("remaining") && !code[i].contains("size") && !code[i].contains("length")) continue;
            if (PER_BYTE_REASON.matcher(raw[i]).find() || (i > 0 && PER_BYTE_REASON.matcher(raw[i - 1]).find())) continue;
            out.add(new Finding(path, i + 1, raw[i]));
        }
        return out;
    }

    static int selfTest() throws IOException {
        int failures = 0;
        String[] planted = {
            "fun f(from: ReadBuffer, to: WriteBuffer, n: Int) {\n    for (i in 0 until n) to.writeByte(from[i])\n}\n",
            "fun f(b: ReadBuffer) {\n    while (b.hasRemaining()) {\n        sum += b.readByte()\n    }\n}\n",
            "fun f(b: ReadBuffer, n: Int) {\n    var i = 0\n    while (i < n && b[i].toInt() != LF) i++\n}\n",
            "fun f(h: HeldBytes) {\n    repeat(h.available()) { copy.writeByte(h.peekByte(it)) }\n}\n",
            "fun f(b: ReadBuffer) {\n    var i = 0\n    while (i < end) {\n        x = b.getUnchecked(i)\n        i++\n    }\n}\n",
            "fun f(b: PlatformBuffer, pos: Int, size: Int) {\n    for (i in 0 until size) { b.set(pos + i, (b.get(pos + i).toInt() xor 1).toByte()) }\n}\n",
            "fun f(from: ReadBuffer, to: WriteBuffer, n: Int) {\n    for (i in 0 until n) to[i] = from[i]\n}\n",
            "fun f(b: ReadBuffer, n: Int): Int {\n    for (i in 0 until n) {\n        if (b[i] == LF) return i\n    }\n    return -1\n}\n",
            "fun f(b: ReadBuffer, n: Int) {\n    (0 until n).forEach { sum += b.readByte() }\n}\n",
            "fun f(b: ReadBuffer) {\n    do {\n        val x = b.readByte()\n    } while (x < 0)\n}\n",
            "fun f(b: PlatformBuffer, n: Int) {\n    for (i in 0 until n) b.set(i, (i xor 1).toByte())\n}\n",
            "fun f(b: ReadBuffer, n: Int): Int {\n    for (i in 0 until n) {\n        if (b.get(i) == LF) return b.get(i + 1)\n    }\n    return -1\n}\n",
            "fun f(b: PlatformBuffer, w: Int, n: Int) {\n    for (i in 0 until n) {\n        b.set(4 * i, w.toInt())\n        b.set(i, w.toByte())\n    }\n}\n"};
        for (String one : planted) {
            if (scan("a/src/jvmMain/A.kt", one).size() != 1) {
                System.err.println("SELFTEST: missed " + one);
                failures++;
            }
        }
        String[] clean = {
            "fun f(b: WriteBuffer) {\n    for (i in 0 until 8) b.writeByte(0)\n}\n",
            "fun f(b: ReadBuffer) {\n    // per-byte: a varint is at most nine bytes and ends at the first clear high bit\n    while (true) {\n        val x = b.readByte()\n    }\n}\n",
            "fun f(b: WriteBuffer) {\n    while (true) { // per-byte: Huffman state machine\n        b.writeByte(1)\n    }\n}\n",
            "fun f(b: ReadBuffer, counts: IntArray, n: Int) {\n    for (i in 0 until n) counts[i] = i\n}\n",
            "fun f(b: ReadBuffer, xs: List<Int>) {\n    xs.forEach { b.readInt() }\n}\n",
            "fun f(xs: List<Long>) {\n    for (x in xs) total += x\n}\n",
            "fun f(b: ReadBuffer) {\n    while (b.remaining() >= 8) sum += b.readLong()\n}\n",
            "fun f(b: PlatformBuffer, from: ReadBuffer, n: Int) {\n    while (i < n) {\n        b.set(at, from, i, minOf(n - i, 64 - at))\n        i += 64\n    }\n}\n",
            "fun f(b: PlatformBuffer) {\n    for (t in 16 until SCHEDULE_WORDS) {\n        b.set(t * WORD_BYTES, x.rotateLeft(1).toInt())\n    }\n}\n",
            "fun f(chunks: ArrayDeque<ReadBuffer>, at: Int): Byte {\n    while (index < chunks.size) {\n        val chunk: ReadBuffer = chunks[index]\n        if (rest < chunk.remaining()) {\n            return chunk.get(chunk.position() + rest)\n        }\n        index++\n    }\n}\n",
            "fun f(needle: ReadBuffer) {\n    while (at <= last) {\n        val same =\n            bulkCompareEquals(\n                getByte = { get(it) },\n                otherGetByte = { needle.get(it) },\n            )\n        at = next(at)\n    }\n}\n",
            "fun f(b: ReadBuffer) {\n    // for (i in 0 until n) b.readByte()\n    val x = \"while (a) b.readByte()\"\n}\n"};
        for (String one : clean) {
            if (!scan("a/src/jvmMain/A.kt", one).isEmpty()) {
                System.err.println("SELFTEST: flagged " + one);
                failures++;
            }
        }
        if (failures == 0) System.out.println("ByteLoopCheck selftest: " + planted.length + " planted caught, " + clean.length + " clean pass");
        return failures;
    }
}
