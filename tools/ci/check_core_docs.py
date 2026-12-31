"""Check inline relative links and ATX heading fragments in core agent guides."""

import re
import sys
from pathlib import Path
from urllib.parse import unquote, urlsplit


def headings(path):
    anchors = set()
    for _, line in prose(path):
        match = re.match(r"^ {0,3}#{1,6}\s+(.+)", line)
        if match:
            title = re.sub(r"\s+#+$", "", match[1].strip())
            slug = re.sub(r"[^\w -]", "", title.lower()).replace(" ", "-")
            anchor = slug
            index = 0
            while anchor in anchors:
                index += 1
                anchor = f"{slug}-{index}"
            anchors.add(anchor)
    return anchors


def prose(path):
    fence = None
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if fence:
            if re.fullmatch(fence[0] + "{%d,}" % len(fence), line.strip()):
                fence = None
        elif match := re.match(r"^ {0,3}(`{3,}|~{3,})", line):
            fence = match[1]
        else:
            yield number, line


def check(root):
    docs = [root / name for name in ("AGENTS.md", "GLOSSARY.md", "docs/ui-guidelines.md")]
    for folder in ("docs/agents", "docs/agents/flows"):
        docs.extend(sorted((root / folder).glob("*.md")))
    count = 0
    errors = []
    for doc in docs:
        for number, line in prose(doc):
            line = re.sub(r"`[^`]*`", "", line)
            for href in re.findall(r"\]\(([^\s)]+)", line):
                url = urlsplit(href)
                if url.scheme or url.netloc:
                    continue
                count += 1
                target = (doc.parent / unquote(url.path)).resolve() if url.path else doc
                if not target.is_relative_to(root) or not target.exists():
                    reason = "missing or outside repository"
                elif (url.fragment and target.suffix.lower() == ".md"
                      and target.is_file() and unquote(url.fragment) not in headings(target)):
                    reason = "missing heading"
                else:
                    continue
                errors.append(f"{doc.relative_to(root)}:{number}: {reason}: {href}")
    print(f"Checked {count} relative links in {len(docs)} core documents")
    return errors


if __name__ == "__main__":
    failures = check(Path.cwd())
    for failure in failures:
        print(failure, file=sys.stderr)
    sys.exit(bool(failures))
