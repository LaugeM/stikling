"""Writes the comment that links to the preview of a pull request and says what to try in it.

GitHub sends the comment as a mail when the preview is first made, so it has to make sense without opening the pull
request. What to try comes from the section "What to try" in the description. Without one it is the description's
first paragraph. A page written as `/light-map` becomes a link to that page in the preview.

Usage: TITLE=... BODY=... COMMIT=... python preview-comment.py <address of the preview>
"""
import os
import re
import sys

HEADING = re.compile(r"^#{1,6}\s")
SECTION = re.compile(r"^#{1,6}\s+what to try\s*$", re.IGNORECASE)
PAGE = re.compile(r"`(/[\w\-/?=&#.%]*)`")


def what_to_try(body):
    """The section "What to try", or the first paragraph when there is none. Empty when there is neither."""
    lines = re.sub(r"<!--.*?-->", "", body.replace("\r\n", "\n"), flags=re.DOTALL).split("\n")
    for start, line in enumerate(lines, 1):
        if SECTION.match(line):
            end = next((i for i in range(start, len(lines)) if HEADING.match(lines[i])), len(lines))
            section = "\n".join(lines[start:end]).strip()
            if section:
                return section
    paragraphs = re.split(r"\n\s*\n", "\n".join("" if HEADING.match(line) else line for line in lines))
    return next((p.strip() for p in paragraphs if p.strip()), "")


def comment(title, body, commit, address):
    text = PAGE.sub(lambda page: f"[{page[1]}]({address}{page[1]})", what_to_try(body))
    parts = [f"**{title}**", f"Open the preview: {address}"]
    if text:
        parts += ["**What to try**", text]
    parts.append(f"It shows commit {commit}. It has no sign-in or sync, and what you add stays in your browser.")
    return "\n\n".join(parts) + "\n"


def main(argv):
    sys.stdout.reconfigure(encoding="utf-8")
    print(comment(os.environ["TITLE"], os.environ.get("BODY", ""), os.environ["COMMIT"], argv[1]), end="")


if __name__ == "__main__":
    main(sys.argv)
