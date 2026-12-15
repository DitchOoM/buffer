#!/usr/bin/env python3
"""Rename the buffer text API to its one surviving name.  Re-runnable: a second run changes nothing.

  scripts/migrate/text-rename-migrate.py [--dry-run] [--list] [--root DIR]...

  readString(length)               -> readText(length)               (lenient UTF-8, the default)
  readString(length, charset)      -> readText(length, charset)      (buffer-text)
  writeString(text)                -> writeText(text)                (lenient UTF-8)
  writeString(text, charset)       -> writeText(text, charset)       (buffer-text)
  import com.ditchoom.buffer.readString / .text.readString / ...    -> the same import with the new name

What it changes, in git-tracked *.kt, *.kts, *.java and *.md files of each --root (default: the current directory):
  a file that imports from `com.ditchoom.buffer[.text]` (a name or `.*`), or sits in package `com.ditchoom.buffer[.text...]`, or
  is a Markdown file that mentions `com.ditchoom.buffer`. In such a file every `readString` / `writeString` identifier is renamed
  and duplicate imports the rename creates are dropped.
What it leaves alone and prints as MANUAL (decide by hand):
  * a file that imports another library's `readString` / `writeString` (kotlinx.io, okio, ...) next to the buffer one;
  * a file that declares its own `fun readString` / `fun writeString`, or calls `readString()` with no length / `readString(timeout`
    (socket's `Reader` / `Writer`: not the buffer extension);
  * semantics: `readString` threw on malformed input on the JVM; `readText(length)` substitutes U+FFFD, like `writeText` always did for
    an unpaired surrogate. A caller that relied on the throw (MQTT 3.1.1 / 5 reject ill-formed UTF-8) uses `readText(length, Utf8.Strict)`;
    every changed file that parses wire text is listed under STRICT-REVIEW (a call in a file whose path or text names mqtt, websocket,
    utf8, topic or protocol).

--list prints every call site (file:line) changed or MANUAL, per root, so a repo's migration can be reviewed before it is applied.
"""
import argparse, os, re, subprocess, sys

EXTS = ('.kt', '.kts', '.java', '.md')
SKIP = ('scripts/migrate/', '.claude/', 'build/', 'node_modules/', 'kotlin-js-store/', 'docs/docs/migration.md')
NAME = re.compile(r'\b(readString|writeString)\b')
BUFFER_IMPORT = re.compile(r'^import com\.ditchoom\.buffer(?:\.text)?\.(?:readString|writeString)\s*$', re.M)
OTHER_IMPORT = re.compile(r'^import (?!com\.ditchoom\.buffer)[\w.]+\.(?:readString|writeString)\s*$', re.M)
OWN_DECL = re.compile(r'\bfun\s+(?:[\w.<>?, ]+\.)?(?:readString|writeString)\b')
NOT_BUFFER_CALL = re.compile(r'\breadString\(\s*\)|\breadString\(\s*(?:timeout|[\w.]*[Tt]imeout)')
ANY_BUFFER_IMPORT = re.compile(r'^import com\.ditchoom\.buffer(?:\.text)?\.(?:\*|[A-Za-z]\w*)\s*$', re.M)
PKG = re.compile(r'^package\s+com\.ditchoom\.buffer(?:\.[\w.]+)?\s*$', re.M)
STRICT_HINT = re.compile(r'mqtt|websocket|utf8|topic|protocol|ws[A-Z]|http', re.I)


def tracked(root):
    out = subprocess.run(['git', '-C', root, 'ls-files', '-z'], capture_output=True, text=True, check=True).stdout
    for p in out.split('\0'):
        if p.endswith(EXTS) and not any(s in p for s in SKIP):
            yield p


def applies(path, text):
    if not NAME.search(text):
        return False
    if path.endswith('.md'):
        return 'com.ditchoom.buffer' in text
    return bool(BUFFER_IMPORT.search(text) or PKG.search(text) or ANY_BUFFER_IMPORT.search(text))


def rename(text):
    text = NAME.sub(lambda m: 'readText' if m.group(1) == 'readString' else 'writeText', text)
    seen, out = set(), []
    for line in text.split('\n'):
        if line.startswith('import com.ditchoom.buffer'):
            if line in seen:
                continue
            seen.add(line)
        out.append(line)
    return '\n'.join(out)


def run(root, dry, listing):
    changed = manual = 0
    for rel in tracked(root):
        path = os.path.join(root, rel)
        try:
            text = open(path, encoding='utf-8').read()
        except (OSError, UnicodeDecodeError):
            continue
        if not applies(rel, text):
            continue
        reasons = []
        if OTHER_IMPORT.search(text):
            reasons.append('imports another library\'s readString/writeString')
        if OWN_DECL.search(text):
            reasons.append('declares its own readString/writeString')
        if NOT_BUFFER_CALL.search(text):
            reasons.append('calls readString() / readString(timeout) (not the buffer extension)')
        sites = [(i + 1, l.strip()) for i, l in enumerate(text.split('\n')) if NAME.search(l)]
        if reasons:
            manual += 1
            print(f'MANUAL {rel}: {"; ".join(reasons)}')
            if listing:
                for n, l in sites:
                    print(f'    {rel}:{n}: {l}')
            continue
        changed += 1
        hint = ' STRICT-REVIEW' if STRICT_HINT.search(rel + '\n' + text) and any('readString' in l for _, l in sites) else ''
        print(f'{"WOULD CHANGE" if dry else "CHANGED"} {rel} ({len(sites)} sites){hint}')
        if listing:
            for n, l in sites:
                print(f'    {rel}:{n}: {l}')
        if not dry:
            open(path, 'w', encoding='utf-8').write(rename(text))
    print(f'{root}: {changed} file(s) {"to change" if dry else "changed"}, {manual} MANUAL')


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--dry-run', action='store_true')
    ap.add_argument('--list', action='store_true')
    ap.add_argument('--root', action='append')
    a = ap.parse_args()
    for root in a.root or ['.']:
        run(root, a.dry_run, a.list)


if __name__ == '__main__':
    sys.exit(main())
