import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Every AAR that ships a native library carries the rule that keeps the functions bound to it by name.
 *
 *     java scripts/AarJniRulesCheck.java --repo <maven repository directory>
 *     java scripts/AarJniRulesCheck.java --selftest
 *
 * JNI binds a function by the name of its class and method. An app that shrinks with R8 and does not use AGP's default rules (which keep
 * native methods) renames the class, and the first call fails with UnsatisfiedLinkError. A rule in some other library of the app, or in
 * the app, hides that for whoever has it. So the AAR itself has to say it: a `jni/<abi>/*.so` entry needs a `proguard.txt` with a rule
 * that keeps `native <methods>`. Red for each AAR that has the library and not the rule. Sources and javadoc archives are not AARs.
 */
public final class AarJniRulesCheck {
    public static void main(String[] args) throws IOException {
        if (args.length == 1 && args[0].equals("--selftest")) System.exit(selfTest());
        if (args.length != 2 || !args[0].equals("--repo")) {
            System.err.println("usage: AarJniRulesCheck --repo <dir> | --selftest");
            System.exit(2);
        }
        Path repo = Path.of(args[1]);
        List<Path> aars;
        try (Stream<Path> s = Files.walk(repo)) {
            aars = s.filter(p -> p.getFileName().toString().endsWith(".aar")).sorted().toList();
        }
        List<String> problems = new ArrayList<>();
        int withNative = 0;
        for (Path aar : aars) {
            String why = problem(aar);
            if (hasNative(aar)) withNative++;
            if (why != null) problems.add(repo.relativize(aar) + ": " + why);
        }
        if (aars.isEmpty()) problems.add("no AAR under " + repo + ": nothing was checked");
        if (!problems.isEmpty()) {
            System.err.println("AarJniRulesCheck (" + problems.size() + "):");
            for (String p : problems) System.err.println("  - " + p);
            System.exit(1);
        }
        System.out.println("AarJniRulesCheck: " + aars.size() + " AARs, " + withNative + " with a native library, each keeps its native methods");
    }

    static boolean hasNative(Path aar) throws IOException {
        try (ZipFile zip = new ZipFile(aar.toFile())) {
            return zip.stream().anyMatch(e -> e.getName().startsWith("jni/") && e.getName().endsWith(".so"));
        }
    }

    /** What is wrong with [aar], or null. */
    static String problem(Path aar) throws IOException {
        if (!hasNative(aar)) return null;
        try (ZipFile zip = new ZipFile(aar.toFile())) {
            ZipEntry rules = zip.getEntry("proguard.txt");
            if (rules == null) return "has a native library (jni/*.so) and no proguard.txt: R8 may rename the class its functions are bound to";
            String text;
            try (InputStream in = zip.getInputStream(rules)) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            boolean keeps = false;
            for (String line : text.split("\n")) {
                String code = line.strip();
                if (code.startsWith("#")) continue;
                if (code.contains("native") && code.contains("<methods>")) keeps = true;
            }
            // The rule may be written over several lines: the keep line, then its body.
            if (!keeps) keeps = text.replaceAll("(?m)^\\s*#.*$", "").replaceAll("\\s+", " ").matches("(?s).*-keep\\S*\\s[^{]*\\{[^}]*native\\s+<methods>.*");
            if (!keeps) return "has a native library (jni/*.so) and a proguard.txt without a rule that keeps `native <methods>`";
        }
        return null;
    }

    static void aar(Path file, boolean library, String rules) throws IOException {
        Files.createDirectories(file.getParent());
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(file))) {
            if (library) {
                z.putNextEntry(new ZipEntry("jni/arm64-v8a/libx.so"));
                z.write(new byte[] {1});
                z.closeEntry();
            }
            if (rules != null) {
                z.putNextEntry(new ZipEntry("proguard.txt"));
                z.write(rules.getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
            z.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            z.write("<manifest/>".getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
    }

    static int selfTest() throws IOException {
        int failures = 0;
        Path dir = Files.createTempDirectory("aar-jni-rules-check");
        try {
            String keep = "-keepclasseswithmembernames,includedescriptorclasses class com.x.** {\n    native <methods>;\n}\n";
            aar(dir.resolve("plain-1.aar"), false, null);
            aar(dir.resolve("kept-1.aar"), true, keep);
            aar(dir.resolve("oneline-1.aar"), true, "-keepclasseswithmembernames class * { native <methods>; }\n");
            aar(dir.resolve("norules-1.aar"), true, null);
            aar(dir.resolve("other-1.aar"), true, "-keep class com.x.Api { *; }\n");
            aar(dir.resolve("commented-1.aar"), true, "# -keepclasseswithmembernames class * { native <methods>; }\n");
            for (String ok : List.of("plain-1.aar", "kept-1.aar", "oneline-1.aar")) {
                String why = problem(dir.resolve(ok));
                if (why != null) { System.err.println("selftest: red on " + ok + ": " + why); failures++; }
            }
            for (String bad : List.of("norules-1.aar", "other-1.aar", "commented-1.aar")) {
                if (problem(dir.resolve(bad)) == null) { System.err.println("selftest: green on " + bad); failures++; }
            }
        } finally {
            try (Stream<Path> s = Files.walk(dir)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        if (failures == 0) System.out.println("AarJniRulesCheck selftest ok");
        return failures == 0 ? 0 : 1;
    }
}
