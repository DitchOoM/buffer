#!/usr/bin/env python3
"""Move one-argument wireSize(value) overrides to
Encoder.wireSize(value, context).  Re-runnable: a second run changes nothing.

  scripts/wire-range-rename.py [--dry-run] [--root DIR] [--list-manual] [--rename-property NEW]

Always: step 2 below.  Only with --rename-property NEW (the owner has not chosen the name yet, so it is
off by default): step 1, renaming the type-level property `wireSize` to NEW.

What it does, in git-tracked *.kt, *.kts, *.java and *.md files (not *.api, not scripts/):
  1. (only with --rename-property NEW) every `wireSize` NOT followed by `(` becomes NEW (property declarations and reads, `[wireSize]`
     KDoc links, generator-emitted text);
  2. a one-argument override `override fun wireSize(value: X): WireSize` becomes the two-argument
     `override fun wireSize(value: X, context: EncodeContext): WireSize` (import added when needed).
What it cannot do (printed by --list-manual, fix by hand): a call `codec.wireSize(value)` on a Codec now
needs a context (`codec.wireSize(value, EncodeContext.Empty)`), and KDoc that names the old per-value form.
Hand-written non-codec `fun wireSize(...)` members (not `override`) are left alone.
"""
import argparse, difflib, os, re, subprocess, sys

BARE = re.compile(r'\bwireSize\b(?!\s*\()')
ONE_ARG_OVERRIDE = re.compile(
    r'^(?P<ind>[ \t]*)(?P<mods>(?:(?:public|internal|private|protected)\s+)?override\s+fun\s+)wireSize\(\s*'
    r'(?P<name>\w+)\s*:\s*(?P<type>[^,()]+(?:\([^()]*\))?[^,()]*?)\s*,?\s*\)(?P<rest>\s*:\s*WireSize)',
    re.M)
CALL_ONE_ARG = re.compile(r'\.wireSize\(\s*[^(),]*(?:\([^()]*\))?[^(),]*\)')
EXTS = ('.kt', '.kts', '.java', '.md')
SKIP = ('scripts/', 'lent-baseline/', 'docs/docs/migration.md', 'codec-snapshots/')


def tracked(root):
    out = subprocess.run(['git', '-C', root, 'ls-files', '-z'], capture_output=True, text=True, check=True).stdout
    for p in out.split('\0'):
        if p.endswith(EXTS) and not any(s in p for s in SKIP):
            yield p


def with_import(text):
    if 'EncodeContext' not in text.split('\n\n', 2)[0] and not re.search(r'^import com\.ditchoom\.buffer\.codec\.(EncodeContext|\*)$', text, re.M):
        pkg = re.search(r'^package\s+([\w.]+)', text, re.M)
        if pkg and pkg.group(1) == 'com.ditchoom.buffer.codec':
            return text
        imports = list(re.finditer(r'^import .*$', text, re.M))
        line = 'import com.ditchoom.buffer.codec.EncodeContext'
        if imports:
            names = sorted([m.group(0) for m in imports] + [line])
            at = names.index(line)
            if at == 0:
                pos = imports[0].start()
            else:
                prev = next(m for m in imports if m.group(0) == names[at - 1])
                pos = prev.end() + 1
            return text[:pos] + line + '\n' + text[pos:]
        if pkg:
            return text[:pkg.end()] + '\n\n' + line + text[pkg.end():]
    return text


def transform(text, new_name=None):
    def two_arg(m):
        ind, name = m.group('ind'), m.group('name')
        return (f"{ind}{m.group('mods')}wireSize(\n{ind}    {name}: {m.group('type').strip()},\n"
                f"{ind}    context: EncodeContext,\n{ind}){m.group('rest').strip() and ': WireSize'}")
    new = ONE_ARG_OVERRIDE.sub(two_arg, text)
    changed_override = new != text
    if new_name:
        new = BARE.sub(new_name, new)
    if changed_override:
        new = with_import(new)
    return new


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dry-run', action='store_true')
    ap.add_argument('--root', default=None)
    ap.add_argument('--list-manual', action='store_true')
    ap.add_argument('--rename-property', metavar='NEW', default=None)
    a = ap.parse_args()
    root = a.root or subprocess.run(['git', 'rev-parse', '--show-toplevel'], capture_output=True, text=True, check=True).stdout.strip()
    files = changed = 0
    for rel in tracked(root):
        path = os.path.join(root, rel)
        try:
            old = open(path, encoding='utf-8').read()
        except (UnicodeDecodeError, FileNotFoundError):
            continue
        if 'wireSize' not in old:
            continue
        files += 1
        new = transform(old, a.rename_property)
        if a.list_manual:
            for i, l in enumerate(new.split('\n'), 1):
                if CALL_ONE_ARG.search(l) or re.search(r'(^|[^.\w])wireSize\(\s*\w+\s*\)', l):
                    print(f'MANUAL {rel}:{i}: {l.strip()}')
        if new != old:
            changed += 1
            if a.dry_run:
                sys.stdout.writelines(difflib.unified_diff(old.splitlines(True), new.splitlines(True), 'a/' + rel, 'b/' + rel))
            else:
                open(path, 'w', encoding='utf-8').write(new)
    print(f'# {files} files mention wireSize, {changed} {"would change" if a.dry_run else "changed"}', file=sys.stderr)


main()
