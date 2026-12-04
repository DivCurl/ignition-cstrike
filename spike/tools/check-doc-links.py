# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Checks the relative links in the project's Markdown docs: each linked file exists, and each
# #anchor matches a heading in its file (GitHub's slugs). python spike/tools/check-doc-links.py
import os
import re
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
DOCS = ["README.md", "CREDITS.md", "media/README.md"] + [
    "docs/" + f for f in sorted(os.listdir(os.path.join(ROOT, "docs"))) if f.endswith(".md")]


def slugs(path):
    out, seen = set(), {}
    fence = False
    for line in open(path, encoding="utf-8"):
        if line.startswith("```"):
            fence = not fence
        if fence:
            continue
        m = re.match(r"#{1,6}\s+(.*?)\s*$", line)
        if not m:
            continue
        s = re.sub(r"[^\w\- ]", "", m.group(1).strip().lower()).replace(" ", "-")
        n = seen.get(s, 0)
        seen[s] = n + 1
        out.add(s if n == 0 else "%s-%d" % (s, n))
    return out


bad = 0
for doc in DOCS:
    path = os.path.join(ROOT, doc)
    text = open(path, encoding="utf-8").read()
    for target in re.findall(r"\]\(([^)\s]+)\)", text):
        if re.match(r"[a-z]+:", target):
            continue
        file, _, anchor = target.partition("#")
        dest = os.path.normpath(os.path.join(os.path.dirname(path), file)) if file else path
        if not os.path.exists(dest):
            print("%s: missing file %s" % (doc, target))
            bad += 1
        elif anchor and dest.endswith(".md") and anchor not in slugs(dest):
            print("%s: missing anchor %s" % (doc, target))
            bad += 1
print("%d bad link(s)" % bad)
sys.exit(1 if bad else 0)
