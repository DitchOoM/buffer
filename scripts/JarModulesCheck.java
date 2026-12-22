import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

/**
 * What a JPMS consumer needs of the published jars, read from the jars themselves.
 *
 *     java scripts/JarModulesCheck.java <jar> [<jar> ...]
 *     java scripts/JarModulesCheck.java --selftest
 *
 * 1. Every jar names itself (`Automatic-Module-Name`), and no two jars share a name.
 * 2. No package is in two jars: the module path refuses the pair at startup.
 * 3. A multi-release jar adds no package of its own under `META-INF/versions/N`: a modular jar with one is refused.
 *
 * `checkSplitPackages` (build-logic) reads the sources and runs in `check`; this reads what was built, so it sees what generated code
 * and the multi-release tiers add. The root build's `checkJarModules` task builds the jars and runs this on them.
 */
public final class JarModulesCheck {
    public static void main(String[] args) throws IOException {
        if (args.length == 1 && args[0].equals("--selftest")) {
            System.exit(selfTest());
        }
        List<Path> jars = new ArrayList<>();
        for (String a : args) jars.add(Path.of(a));
        List<String> problems = check(jars);
        if (!problems.isEmpty()) {
            System.err.println("JarModulesCheck (" + problems.size() + "):");
            for (String p : problems) System.err.println("  - " + p);
            System.exit(1);
        }
        System.out.println("JarModulesCheck: " + jars.size() + " jars, every one named, no name or package shared");
    }

    static List<String> check(List<Path> jars) throws IOException {
        List<String> problems = new ArrayList<>();
        Map<String, List<String>> names = new TreeMap<>();
        Map<String, List<String>> owners = new TreeMap<>();
        for (Path path : jars) {
            String jarName = path.getFileName().toString();
            try (JarFile jar = new JarFile(path.toFile())) {
                Manifest manifest = jar.getManifest();
                String name = manifest == null ? null : manifest.getMainAttributes().getValue("Automatic-Module-Name");
                if (name == null || name.isBlank()) problems.add(jarName + " has no Automatic-Module-Name");
                else names.computeIfAbsent(name, k -> new ArrayList<>()).add(jarName);
                Set<String> base = new LinkedHashSet<>();
                Map<String, String> versioned = new LinkedHashMap<>();
                jar.stream().filter(e -> !e.isDirectory() && e.getName().endsWith(".class")).forEach(e -> {
                    String entry = e.getName();
                    int slash = entry.lastIndexOf('/');
                    if (slash < 0) return;
                    String dir = entry.substring(0, slash);
                    if (dir.startsWith("META-INF/versions/")) {
                        String inner = dir.substring("META-INF/versions/".length());
                        int cut = inner.indexOf('/');
                        if (cut >= 0) versioned.put(inner.substring(cut + 1).replace('/', '.'), dir);
                    } else if (!dir.startsWith("META-INF")) {
                        base.add(dir.replace('/', '.'));
                    }
                });
                for (String pkg : base) owners.computeIfAbsent(pkg, k -> new ArrayList<>()).add(jarName);
                versioned.forEach((pkg, dir) -> {
                    if (!base.contains(pkg)) problems.add(jarName + ": " + dir + " adds package " + pkg + " that the base tier does not have");
                });
            }
        }
        names.forEach((name, in) -> {
            if (in.size() > 1) problems.add("module name " + name + " is on " + String.join(", ", in));
        });
        owners.forEach((pkg, in) -> {
            if (in.size() > 1) problems.add("package " + pkg + " is in " + String.join(", ", in));
        });
        return problems;
    }

    // ---- self test: jars built here, each with one fault, and one clean pair

    static void jar(Path file, String moduleName, String... entries) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        if (moduleName != null) manifest.getMainAttributes().putValue("Automatic-Module-Name", moduleName);
        try (OutputStream out = Files.newOutputStream(file);
             JarOutputStream jar = new JarOutputStream(out, manifest)) {
            for (String e : entries) {
                jar.putNextEntry(new JarEntry(e));
                jar.write("x".getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
    }

    static int selfTest() throws IOException {
        Path dir = Files.createTempDirectory("jar-modules-check");
        int failures = 0;
        Path a = dir.resolve("a.jar"), b = dir.resolve("b.jar"), c = dir.resolve("c.jar"), d = dir.resolve("d.jar"), e = dir.resolve("e.jar");
        jar(a, "x.a", "x/a/One.class", "x/a/sub/Two.class");
        jar(b, "x.b", "x/b/Three.class");
        failures += expect("a clean pair passes", check(List.of(a, b)), List.of());
        jar(c, "x.c", "x/a/Four.class");
        failures += expect("a package in two jars fails", check(List.of(a, c)), List.of("package x.a is in a.jar, c.jar"));
        jar(d, null, "x/d/Five.class");
        failures += expect("a jar with no module name fails", check(List.of(d)), List.of("d.jar has no Automatic-Module-Name"));
        jar(e, "x.a", "x/e/Six.class");
        failures += expect("two jars with one module name fail", check(List.of(a, e)), List.of("module name x.a is on a.jar, e.jar"));
        Path f = dir.resolve("f.jar");
        jar(f, "x.f", "x/f/Base.class", "META-INF/versions/21/x/f/Base.class", "META-INF/versions/21/x/f/ffm/Extra.class");
        failures += expect("a versioned tier with a package of its own fails", check(List.of(f)),
            List.of("f.jar: META-INF/versions/21/x/f/ffm adds package x.f.ffm that the base tier does not have"));
        System.out.println(failures == 0 ? "selftest ok" : "selftest FAILED: " + failures);
        return failures == 0 ? 0 : 1;
    }

    static int expect(String what, List<String> got, List<String> want) {
        boolean ok = got.equals(want);
        System.out.println((ok ? "ok    " : "FAIL  ") + what + (ok ? "" : ": got " + got + ", want " + want));
        return ok ? 0 : 1;
    }
}
