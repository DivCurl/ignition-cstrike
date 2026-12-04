# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""The start page's Matches and Players cards as plain text (what a visitor reads there), from the
page's HTML on stdin. Used by match-e2e.sh to record teams and score as the match goes on."""
import html, re, sys

page = sys.stdin.buffer.read().decode("utf-8", "replace")
sys.stdout.reconfigure(encoding="utf-8")
start = page.find(">Matches<")
end = page.find("Gateway:", start)
text = re.sub(r"<[^>]+>", " ", page[start + 1:end if end > 0 else None])
print(re.sub(r"\s+", " ", html.unescape(text)).strip())
