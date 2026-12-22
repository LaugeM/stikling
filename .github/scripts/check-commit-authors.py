"""Stops a pull request from LaugeM that credits someone who had nothing to do with it.

A coding agent without a git identity can make one up, and GitHub gives the credit to whoever owns that
address. deploy.yml runs this only on pull requests opened by LaugeM, so everyone else keeps the credit
for their own work. It looks at authors, committers and Co-authored-by lines, since all three can name a
person on GitHub. The log is public, so it never prints a name or an address from a commit.

Usage: check-commit-authors.py <base> <head>
"""
import re
import subprocess
import sys

OWNER = {"46719124+laugem@users.noreply.github.com", "laugem@users.noreply.github.com"}
# The committer of merges and edits made on github.com. It is never an author.
GITHUB = "noreply@github.com"
BOT = re.compile(r"\d+\+[a-z0-9-]+\[bot\]@users\.noreply\.github\.com")
CO_AUTHOR = re.compile(r"^\s*co-authored-by:(.*)$", re.IGNORECASE | re.MULTILINE)


def is_known(email):
    email = email.strip().lower()
    return email in OWNER or BOT.fullmatch(email) is not None


def problems(author, committer, message):
    """The parts of one commit that name someone else, as words for the log."""
    found = []
    if not is_known(author):
        found.append("author")
    if not is_known(committer) and committer.strip().lower() != GITHUB:
        found.append("committer")
    for line in CO_AUTHOR.findall(message):
        address = re.search(r"<([^<>]*)>", line)
        if address is None or not is_known(address.group(1)):
            found.append("co-author")
            break
    return found


def commits(base, head):
    """(hash, author address, committer address, message) for each commit in head that isn't in base."""
    log = subprocess.run(
        ["git", "log", "-z", "--format=%H%n%ae%n%ce%n%B", f"{base}..{head}"],
        check=True, capture_output=True, text=True, encoding="utf-8", errors="replace",
    ).stdout
    for entry in filter(None, log.split("\0")):
        yield entry.split("\n", 3)


def main(base, head):
    checked = failed = 0
    for sha, author, committer, message in commits(base, head):
        checked += 1
        found = problems(author, committer, message)
        if found:
            failed += 1
            print(f"{sha[:8]} names someone other than LaugeM or a bot as {' and '.join(found)}")
    if failed:
        print("Set the right author on these commits and push the branch again. "
              "`git log --format=fuller` shows who they name.")
        print("If the work really is someone else's, LaugeM can add the label other-authors to the pull request "
              "and run this job again.")
        return 1
    if not checked:
        print("Found no commits to check, so something is wrong with the range.")
        return 1
    print(f"All {checked} commits are by LaugeM or a bot")
    return 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]))
