#!/usr/bin/env python3
"""Every published JVM variant says which Java it needs, and no Android variant does.

    scripts/check-jvm-version.py --repo <maven repository directory> --expect <Java version> [--except module=version ...]
    scripts/check-jvm-version.py --selftest

`org.gradle.jvm.version` in the Gradle module metadata is what makes a build on an older Java fail at resolution, with both versions in
the message, and not at run time with UnsupportedClassVersionError. Red for each JVM variant that has no version, another one than
expected, one lower than the class files of its jar need, or a jar that is not
there to look at. Red for an Android variant that has a version (an app must be able to
choose it whatever Java it compiles for) or does not say that it is an AAR (a plain Java build that is refused the JVM variant would
get it, in silence). And red for a repository without any JVM variant, so that a changed layout cannot pass by checking nothing.
"""
import io
import json
import pathlib
import sys
import tempfile
import zipfile

VERSION = "org.gradle.jvm.version"
PLATFORM = "org.jetbrains.kotlin.platform.type"
ENVIRONMENT = "org.gradle.jvm.environment"
ELEMENTS = "org.gradle.libraryelements"
FIRST_MAJOR = 44  # a class file's major version is the Java version plus 44


def java_of(jar):
    """The newest Java version that a class outside META-INF/versions needs."""
    with zipfile.ZipFile(jar) as z:
        names = [n for n in z.namelist() if n.endswith(".class") and not n.startswith("META-INF/")]
        return max((int.from_bytes(z.open(n).read(8)[6:8], "big") - FIRST_MAJOR for n in names), default=0)


def check(repo, expect, exceptions):
    problems, seen = [], 0
    for module in sorted(repo.rglob("*.module")):
        root = json.loads(module.read_text())
        name = root["component"]["module"]
        for variant in root["variants"]:
            attributes = variant.get("attributes", {})
            if attributes.get("org.gradle.category") != "library":
                continue
            where = f"{module.relative_to(repo)}: {variant['name']}"
            version = attributes.get(VERSION)
            android = attributes.get(PLATFORM) == "androidJvm" or attributes.get(ENVIRONMENT) == "android"
            if android:
                if version is not None:
                    problems.append(f"{where}: an Android variant asks for Java {version}")
                if attributes.get(ELEMENTS) != "aar":
                    problems.append(f"{where}: an Android variant does not say that it is an AAR")
                continue
            if attributes.get(PLATFORM) != "jvm" and attributes.get(ENVIRONMENT) != "standard-jvm":
                continue
            seen += 1
            want = exceptions.get(name, expect)
            if version != want:
                problems.append(f"{where}: {VERSION} is {version}, expected {want}")
            for file in variant.get("files", []):
                jar = module.parent / file["url"]
                if jar.suffix != ".jar":
                    continue
                if not jar.exists():
                    problems.append(f"{where}: its {file['url']} is not there, so its classes were not checked")
                elif version is not None and java_of(jar) > version:
                    problems.append(f"{where}: says Java {version}, its classes need {java_of(jar)}")
    if seen == 0:
        problems.append(f"no JVM variant under {repo}: nothing was checked")
    return problems, seen


def selftest():
    def jar(java):
        out = io.BytesIO()
        with zipfile.ZipFile(out, "w") as z:
            z.writestr("a/A.class", bytes([0xCA, 0xFE, 0xBA, 0xBE, 0, 0, 0, java + FIRST_MAJOR]))
            z.writestr("META-INF/versions/21/a/A.class", bytes([0xCA, 0xFE, 0xBA, 0xBE, 0, 0, 0, 21 + FIRST_MAJOR]))
        return out.getvalue()

    def run(variants, java=17, exceptions=None):
        with tempfile.TemporaryDirectory() as d:
            repo = pathlib.Path(d)
            (repo / "a-1.jar").write_bytes(jar(java))
            (repo / "a-1.module").write_text(json.dumps({"component": {"module": "a"}, "variants": variants}))
            return check(repo, 17, exceptions or {})[0]

    def variant(platform, version, elements="aar", url="a-1.jar"):
        attributes = {"org.gradle.category": "library", PLATFORM: platform}
        if platform == "androidJvm":
            attributes[ELEMENTS] = elements
        if version is not None:
            attributes[VERSION] = version
        return {"name": platform, "attributes": attributes, "files": [{"url": url}]}

    cases = [
        ("a JVM variant at 17 passes", run([variant("jvm", 17), variant("androidJvm", None), variant("js", None)]), []),
        ("a JVM variant without a version", run([variant("jvm", None)]), ["is None, expected 17"]),
        ("a JVM variant with another version", run([variant("jvm", 11)], java=11), ["is 11, expected 17"]),
        ("classes newer than the version", run([variant("jvm", 17)], java=21), ["its classes need 21"]),
        ("an Android variant with a version", run([variant("jvm", 17), variant("androidJvm", 17)]), ["an Android variant asks for Java 17"]),
        ("an Android variant that hides its AAR", run([variant("jvm", 17), variant("androidJvm", None, "jar")]), ["it is an AAR"]),
        ("a module with a lower version of its own", run([variant("jvm", 11)], java=11, exceptions={"a": 11}), []),
        ("a jar that is not there", run([variant("jvm", 17, url="b-1.jar")]), ["b-1.jar is not there"]),
        ("nothing to check", run([variant("js", None)]), ["nothing was checked"]),
    ]
    failed = 0
    for name, got, want in cases:
        if len(got) != len(want) or any(w not in g for g, w in zip(got, want)):
            print(f"selftest: {name}: {got}", file=sys.stderr)
            failed += 1
    print("check-jvm-version selftest " + ("ok" if failed == 0 else "FAILED"))
    return failed


def main(args):
    if args == ["--selftest"]:
        return 1 if selftest() else 0
    if len(args) < 4 or args[0] != "--repo" or args[2] != "--expect":
        print(__doc__, file=sys.stderr)
        return 2
    exceptions = {}
    for pair in args[5:] if len(args) > 4 and args[4] == "--except" else []:
        name, version = pair.split("=")
        exceptions[name] = int(version)
    problems, seen = check(pathlib.Path(args[1]), int(args[3]), exceptions)
    for problem in problems:
        print(f"FAIL: {problem}", file=sys.stderr)
    if not problems:
        print(f"check-jvm-version: {seen} JVM variants, each says the Java it needs")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
