import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.tools.ToolProvider;

/**
 * Every class of a program links against its superclasses: what the runtime refuses when it loads the class, found without running it.
 *
 *     java scripts/ClassLinkCheck.java <jar, aar or classes dir>...     one program: a runtime classpath, dependencies included
 *     java scripts/ClassLinkCheck.java --android <android.jar> <...>    the same, on Android: java.* is what that android.jar has
 *     java scripts/ClassLinkCheck.java --repo <maven repository>        what is published: its AARs as one program, its JVM jars as another
 *     java scripts/ClassLinkCheck.java --selftest
 *
 * The compiler checks this inside one compilation only. It breaks when the classes of one program come from separate builds: a module
 * compiled against another version of its dependency, or a library that R8 shrank alone (it seals what nothing in the library
 * overrides, and a class of another module overrides it). D8 does not look, and ART and HotSpot throw a LinkageError at the first use.
 * Red is what both of them refuse:
 *
 *   - a method overrides a final method of a superclass (same name and descriptor, not private, not static, and visible: a package-private
 *     method of another package is not overridden, both runtimes give the two methods places of their own),
 *   - the superclass is final, is an interface, or is package-private in another package,
 *   - an interface is a class, or is package-private in another package.
 *
 * A superclass that is not in the program fails for our own classes (com.ditchoom). For a dependency's class it is counted only:
 * libraries carry classes for optional dependencies. A multi-release jar is checked once for each Java version it has classes for.
 */
public final class ClassLinkCheck {
    static final int PUBLIC = 0x1, PRIVATE = 0x2, PROTECTED = 0x4, STATIC = 0x8, FINAL = 0x10, INTERFACE = 0x200;
    static final String OURS = "com/ditchoom/";

    record Method(int access, String signature) {}

    record Type(int access, String name, String superName, List<String> interfaces, List<Method> methods) {
        String packageName() {
            return name.substring(0, Math.max(0, name.lastIndexOf('/')));
        }

        boolean sees(Type other, int access) {
            return (access & (PUBLIC | PROTECTED)) != 0 || (access & PRIVATE) == 0 && packageName().equals(other.packageName());
        }
    }

    /** The classes of one program by Java version: 0 is every jar's own, N what META-INF/versions/N puts over it. */
    static final class Program {
        final TreeMap<Integer, Map<String, Type>> layers = new TreeMap<>(Map.of(0, new HashMap<>()));
        final Map<String, Type> platform = new HashMap<>();
        boolean isAndroid;

        void add(Path place) throws IOException {
            if (Files.isDirectory(place)) {
                try (Stream<Path> files = Files.walk(place)) {
                    for (Path f : files.filter(p -> p.toString().endsWith(".class")).toList()) {
                        put(place.relativize(f).toString().replace('\\', '/'), Files.readAllBytes(f), layers);
                    }
                }
            } else {
                try (InputStream in = Files.newInputStream(place)) {
                    addZip(in, place.toString().endsWith(".aar"), layers);
                }
            }
        }

        void android(Path androidJar) throws IOException {
            isAndroid = true;
            TreeMap<Integer, Map<String, Type>> own = new TreeMap<>(Map.of(0, platform));
            try (InputStream in = Files.newInputStream(androidJar)) {
                addZip(in, false, own);
            }
            if (!platform.containsKey("java/lang/Object")) throw new IOException("no java.lang.Object in " + androidJar);
        }

        private void addZip(InputStream raw, boolean aar, TreeMap<Integer, Map<String, Type>> to) throws IOException {
            ZipInputStream zip = new ZipInputStream(new BufferedInputStream(raw));
            for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                String n = e.getName();
                if (aar && (n.equals("classes.jar") || n.startsWith("libs/") && n.endsWith(".jar"))) {
                    addZip(new ByteArrayInputStream(zip.readAllBytes()), false, to);
                } else if (!aar && n.endsWith(".class")) {
                    put(n, zip.readAllBytes(), to);
                }
            }
        }

        private void put(String path, byte[] bytes, TreeMap<Integer, Map<String, Type>> to) throws IOException {
            if (path.endsWith("module-info.class")) return;
            int version = 0;
            if (path.startsWith("META-INF/")) {
                if (!path.startsWith("META-INF/versions/") || isAndroid) return;
                version = Integer.parseInt(path.split("/")[2]);
            }
            Type t = read(new ByteArrayInputStream(bytes));
            // The first on the classpath wins, as at run time.
            to.computeIfAbsent(version, v -> new HashMap<>()).putIfAbsent(t.name, t);
        }

        int size() {
            return layers.values().stream().mapToInt(Map::size).sum();
        }

        private Type find(String name, Map<String, Type> classes) throws IOException {
            Type t = classes.get(name);
            if (t == null) t = platform.get(name);
            if (t != null || isAndroid && name.startsWith("java/")) return t;
            try (InputStream in = ClassLoader.getPlatformClassLoader().getResourceAsStream(name + ".class")) {
                if (in == null) return null;
                t = read(in);
                platform.put(name, t);
                return t;
            }
        }

        /** What is wrong, one line each; [unresolved] takes the superclasses of dependencies that are not in the program. */
        TreeSet<String> problems(Collection<String> unresolved) throws IOException {
            TreeSet<String> found = new TreeSet<>();
            Map<String, Type> classes = new HashMap<>();
            for (Map<String, Type> layer : layers.values()) {
                classes.putAll(layer);
                for (Type t : classes.values()) check(t, classes, found, unresolved);
            }
            return found;
        }

        private void check(Type t, Map<String, Type> classes, Collection<String> found, Collection<String> unresolved) throws IOException {
            for (String i : t.interfaces) {
                Type face = find(i, classes);
                if (face == null) missing(t, i, found, unresolved);
                else if ((face.access & INTERFACE) == 0) found.add(t.name + " implements " + i + ", which is a class");
                else if (!t.sees(face, face.access)) found.add(t.name + " implements " + i + ", which is not public");
            }
            if (t.superName == null || (t.access & INTERFACE) != 0) return;
            Type parent = find(t.superName, classes);
            if (parent == null) {
                missing(t, t.superName, found, unresolved);
                return;
            }
            if ((parent.access & INTERFACE) != 0) found.add(t.name + " extends " + parent.name + ", which is an interface");
            if ((parent.access & FINAL) != 0) found.add(t.name + " extends " + parent.name + ", which is final");
            if (!t.sees(parent, parent.access)) found.add(t.name + " extends " + parent.name + ", which is not public");
            Map<String, Method> own = new HashMap<>();
            for (Method m : t.methods) {
                if ((m.access & (PRIVATE | STATIC)) == 0 && !m.signature.startsWith("<")) own.put(m.signature, m);
            }
            // A superclass further up that is missing is reported at the class that names it.
            for (Type up = parent; up != null; up = up.superName == null ? null : find(up.superName, classes)) {
                for (Method m : up.methods) {
                    if ((m.access & FINAL) != 0 && (m.access & (PRIVATE | STATIC)) == 0 && own.containsKey(m.signature) && t.sees(up, m.access)) {
                        found.add(t.name + "." + m.signature + " overrides the final method of " + up.name);
                    }
                }
            }
        }

        private static void missing(Type t, String name, Collection<String> found, Collection<String> unresolved) {
            if (t.name.startsWith(OURS)) found.add(t.name + " needs " + name + ", which is not in the program");
            else unresolved.add(name);
        }
    }

    public static void main(String[] args) throws Exception {
        List<String> rest = new ArrayList<>(List.of(args));
        if (rest.equals(List.of("--selftest"))) System.exit(selftest());
        if (rest.size() == 2 && rest.get(0).equals("--repo")) System.exit(repository(Path.of(rest.get(1))));
        Program program = new Program();
        if (rest.size() > 2 && rest.get(0).equals("--android")) {
            program.android(Path.of(rest.get(1)));
            rest = rest.subList(2, rest.size());
        }
        if (rest.isEmpty() || rest.get(0).startsWith("--")) {
            System.err.println("usage: ClassLinkCheck [--android <android.jar>] <jar, aar or classes dir>... | --repo <dir> | --selftest");
            System.exit(2);
        }
        for (String place : rest) program.add(Path.of(place));
        System.exit(report(rest.size() + " places", program));
    }

    static int report(String what, Program program) throws IOException {
        if (program.size() == 0) {
            System.err.println("ClassLinkCheck: no class in " + what + ": nothing was checked");
            return 1;
        }
        TreeSet<String> unresolved = new TreeSet<>();
        TreeSet<String> problems = program.problems(unresolved);
        if (!problems.isEmpty()) {
            System.err.println("ClassLinkCheck: " + problems.size() + " in " + what + ", each a LinkageError on the first use:");
            for (String p : problems) System.err.println("  - " + p);
            return 1;
        }
        System.out.println("ClassLinkCheck: " + program.size() + " classes of " + what + " link; "
            + unresolved.size() + " superclasses of dependencies are not there" + (unresolved.isEmpty() ? "" : ", such as " + unresolved.first()));
        return 0;
    }

    /**
     * The AARs of a repository as one program and its JVM jars as another. Their dependencies are not in it, so a superclass from
     * another library is not an error here; the classpath form checks those.
     */
    static int repository(Path repo) throws IOException {
        List<Path> files;
        try (Stream<Path> s = Files.walk(repo)) {
            files = s.filter(Files::isRegularFile).sorted().toList();
        }
        int result = 0;
        for (String kind : List.of(".aar", ".jar")) {
            Program program = new Program();
            int count = 0;
            for (Path f : files) {
                String n = f.getFileName().toString();
                if (!n.endsWith(kind) || n.endsWith("-sources.jar") || n.endsWith("-javadoc.jar")) continue;
                program.add(f);
                count++;
            }
            String what = count + " published " + kind + " files";
            if (program.size() == 0) {
                System.err.println("ClassLinkCheck: no class in " + what + " under " + repo + ": nothing was checked");
                result = 1;
                continue;
            }
            TreeSet<String> problems = program.problems(new TreeSet<>());
            problems.removeIf(p -> p.endsWith("which is not in the program") && !p.contains(" needs " + OURS));
            for (String p : problems) System.err.println("  - " + what + ": " + p);
            if (problems.isEmpty()) System.out.println("ClassLinkCheck: " + program.size() + " classes of " + what + " link");
            else result = 1;
        }
        return result;
    }

    static Type read(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(raw));
        if (in.readInt() != 0xCAFEBABE) throw new IOException("not a class file");
        in.readInt();
        int count = in.readUnsignedShort();
        String[] text = new String[count];
        int[] index = new int[count];
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1 -> text[i] = in.readUTF();
                case 3, 4, 9, 10, 11, 12, 17, 18 -> in.readInt();
                case 5, 6 -> {
                    in.readLong();
                    i++;
                }
                case 7, 8, 16, 19, 20 -> index[i] = in.readUnsignedShort();
                case 15 -> in.skipNBytes(3);
                default -> throw new IOException("constant pool tag " + tag);
            }
        }
        int access = in.readUnsignedShort();
        String name = text[index[in.readUnsignedShort()]];
        int parent = in.readUnsignedShort();
        List<String> interfaces = new ArrayList<>();
        for (int n = in.readUnsignedShort(); n > 0; n--) interfaces.add(text[index[in.readUnsignedShort()]]);
        List<Method> methods = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            for (int n = in.readUnsignedShort(); n > 0; n--) {
                int flags = in.readUnsignedShort();
                String signature = text[in.readUnsignedShort()] + text[in.readUnsignedShort()];
                if (pass == 1) methods.add(new Method(flags, signature));
                for (int a = in.readUnsignedShort(); a > 0; a--) {
                    in.readUnsignedShort();
                    in.skipNBytes(in.readInt());
                }
            }
        }
        return new Type(access, name, parent == 0 ? null : text[index[parent]], interfaces, methods);
    }

    /** One fault, or none: [base] is compiled as [open] for its subclass and then replaced by [sealed], as separate builds do. */
    record Case(String name, String open, String sealed, String user, String expected) {}

    static int selftest() throws Exception {
        String user = "package b; public class User extends a.Base { public int turn() { return 2; } }";
        List<Case> cases = List.of(
            new Case("an open method", "public class Base { public int turn() { return 1; } }", "public class Base { public int turn() { return 1; } }", user, null),
            new Case("a sealed method", "public class Base { public int turn() { return 1; } }", "public class Base { public final int turn() { return 1; } }", user,
                "b/User.turn()I overrides the final method of a/Base"),
            new Case("another descriptor", "public class Base { public int turn() { return 1; } }", "public class Base { public final long turn() { return 1; } }", user, null),
            new Case("package-private of another package", "public class Base { }", "public class Base { final int turn() { return 1; } }", user, null),
            new Case("private", "public class Base { }", "public class Base { private final int turn() { return 1; } }", user, null),
            new Case("a final class", "public class Base { }", "public final class Base { }", user, "b/User extends a/Base, which is final"),
            new Case("a class that is not public", "public class Base { }", "class Base { }", user, "b/User extends a/Base, which is not public"),
            new Case("an interface that became a class", "public interface Base { }", "public class Base { }", "package b; public class User implements a.Base { }",
                "b/User implements a/Base, which is a class"));
        int red = 0;
        Path work = Files.createTempDirectory("class-link-selftest");
        try {
            for (int i = 0; i < cases.size(); i++) {
                Case c = cases.get(i);
                Path open = work.resolve(i + "/open"), sealed = work.resolve(i + "/sealed"), users = work.resolve(i + "/user");
                compile(open, null, "Base", "package a; " + c.open);
                compile(sealed, null, "Base", "package a; " + c.sealed);
                compile(users, open, "User", c.user);
                Program program = new Program();
                program.add(sealed);
                program.add(users);
                List<String> found = List.copyOf(program.problems(new TreeSet<>()));
                List<String> expected = c.expected == null ? List.of() : List.of(c.expected);
                // The rule is the runtime's: this JVM refuses exactly the classes that are named.
                boolean refused = !loads(sealed, users);
                if (!found.equals(expected) || refused != (c.expected != null)) {
                    System.err.println("ClassLinkCheck selftest FAILED, " + c.name + ": found " + found + ", expected " + expected + ", refused by the JVM: " + refused);
                    red++;
                }
            }
        } finally {
            try (Stream<Path> s = Files.walk(work)) {
                for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
        if (red == 0) System.out.println("ClassLinkCheck selftest ok: " + cases.size() + " programs, each judged as this JVM judges it");
        return red == 0 ? 0 : 1;
    }

    static boolean loads(Path... places) throws IOException {
        java.net.URL[] urls = new java.net.URL[places.length];
        for (int i = 0; i < places.length; i++) urls[i] = places[i].toUri().toURL();
        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            Class.forName("b.User", true, loader);
            return true;
        } catch (LinkageError refused) {
            return false;
        } catch (ClassNotFoundException e) {
            throw new IOException(e);
        }
    }

    static void compile(Path out, Path classpath, String name, String source) throws IOException {
        Files.createDirectories(out);
        Path file = Files.createDirectories(out.resolveSibling(out.getFileName() + "-src")).resolve(name + ".java");
        Files.writeString(file, source);
        int rc = ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, "-d", out.toString(), "-cp", classpath == null ? out.toString() : classpath.toString(), file.toString());
        if (rc != 0) throw new IOException("selftest source of " + name + " does not compile: " + source);
    }
}
