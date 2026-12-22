import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Every published AAR asks apps for the same compileSdk: the one number the build writes, not whatever its module compiled with.
 *
 *     java scripts/AarMetadataCheck.java --repo <maven repository directory> --expect <minCompileSdk>
 *     java scripts/AarMetadataCheck.java --selftest
 *
 * AGP writes `minCompileSdk` into META-INF/com/android/build/gradle/aar-metadata.properties of each AAR, and an app that compiles
 * with a lower compileSdk cannot use the AAR at all. Left to its default it is the library's own compileSdk, so a module that
 * forgets the shared setting (root build.gradle.kts, `minCompileSdkOfApps`) would raise the floor for every app that uses it. Red
 * for each AAR that says another number, or none. Sources and javadoc archives are not AARs and are not read.
 */
public final class AarMetadataCheck {
    static final String ENTRY = "META-INF/com/android/build/gradle/aar-metadata.properties";

    public static void main(String[] args) throws IOException {
        if (args.length == 1 && args[0].equals("--selftest")) System.exit(selfTest());
        if (args.length != 4 || !args[0].equals("--repo") || !args[2].equals("--expect")) {
            System.err.println("usage: AarMetadataCheck --repo <dir> --expect <minCompileSdk> | --selftest");
            System.exit(2);
        }
        Path repo = Path.of(args[1]);
        int expect = Integer.parseInt(args[3]);
        List<Path> aars;
        try (Stream<Path> s = Files.walk(repo)) {
            aars = s.filter(p -> p.getFileName().toString().endsWith(".aar")).sorted().toList();
        }
        List<String> problems = check(repo, aars, expect);
        if (aars.isEmpty()) problems.add("no AAR under " + repo + ": nothing was checked");
        if (!problems.isEmpty()) {
            System.err.println("AarMetadataCheck (" + problems.size() + "):");
            for (String p : problems) System.err.println("  - " + p);
            System.exit(1);
        }
        System.out.println("AarMetadataCheck: " + aars.size() + " AARs, every one says minCompileSdk=" + expect);
    }

    static List<String> check(Path base, List<Path> aars, int expect) throws IOException {
        List<String> problems = new ArrayList<>();
        for (Path aar : aars) {
            String name = base.relativize(aar).toString();
            String found = minCompileSdk(aar);
            if (found == null) problems.add(name + ": no minCompileSdk in " + ENTRY);
            else if (!found.equals(String.valueOf(expect))) problems.add(name + ": minCompileSdk=" + found + ", expected " + expect);
        }
        return problems;
    }

    static String minCompileSdk(Path aar) throws IOException {
        try (ZipFile zip = new ZipFile(aar.toFile())) {
            ZipEntry e = zip.getEntry(ENTRY);
            if (e == null) return null;
            try (InputStream in = zip.getInputStream(e)) {
                Properties p = new Properties();
                p.load(in);
                return p.getProperty("minCompileSdk");
            }
        }
    }

    static void aar(Path file, String metadata) throws IOException {
        Files.createDirectories(file.getParent());
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(file))) {
            if (metadata != null) {
                z.putNextEntry(new ZipEntry(ENTRY));
                z.write(metadata.getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
            z.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            z.write("<manifest/>".getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
    }

    static int selfTest() throws IOException {
        int failures = 0;
        Path dir = Files.createTempDirectory("aar-metadata-check");
        try {
            String at36 = "aarFormatVersion=1.0\nminCompileSdk=36\nminCompileMinorSdk=0\n";
            aar(dir.resolve("com/x/a/1/a-1.aar"), at36);
            aar(dir.resolve("com/x/b/1/b-1.aar"), at36);
            List<Path> all = List.of(dir.resolve("com/x/a/1/a-1.aar"), dir.resolve("com/x/b/1/b-1.aar"));
            if (!check(dir, all, 36).isEmpty()) { System.err.println("selftest: red on AARs that all say 36"); failures++; }
            List<String> wrong = check(dir, all, 37);
            if (wrong.size() != 2 || !wrong.get(0).contains("minCompileSdk=36, expected 37")) { System.err.println("selftest: not red on a wrong number: " + wrong); failures++; }
            aar(dir.resolve("com/x/c/1/c-1.aar"), "aarFormatVersion=1.0\nminCompileSdk=37\n");
            aar(dir.resolve("com/x/d/1/d-1.aar"), null);
            List<Path> mixed = new ArrayList<>(all);
            mixed.add(dir.resolve("com/x/c/1/c-1.aar"));
            mixed.add(dir.resolve("com/x/d/1/d-1.aar"));
            List<String> found = check(dir, mixed, 36);
            if (found.size() != 2 || !found.get(0).contains("c-1.aar: minCompileSdk=37") || !found.get(1).contains("d-1.aar: no minCompileSdk")) {
                System.err.println("selftest: a module that forgot the setting (37) or has no metadata was not named: " + found);
                failures++;
            }
        } finally {
            try (Stream<Path> s = Files.walk(dir)) {
                s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        if (failures == 0) System.out.println("AarMetadataCheck selftest ok");
        return failures == 0 ? 0 : 1;
    }
}
