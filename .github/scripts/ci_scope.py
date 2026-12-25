"""Decides whether a pull request's changed files need the .NET, Bicep and Docker checks in deploy.yml.

Only files matching the strict Android and Markdown allowlist skip the .NET steps. Anything else,
including docs/dev/always-wrong.*.txt, golden vectors, workflows, scripts, or an empty/unreadable diff,
runs the full build and tests.
"""
import re
import subprocess
import sys

SKIP_DOTNET = re.compile(r"^(android/|tools/phone/|docs/.*\.md$|[^/]+\.md$)")


def needs_dotnet(paths):
    """Returns True unless every changed path is a known Android-only or Markdown-only file."""
    cleaned = [p.strip().replace("\\", "/") for p in paths if p and p.strip()]
    if not cleaned:
        return True
    return any(not SKIP_DOTNET.match(path) for path in cleaned)


def changed_paths(base, head, cwd=None):
    """Files changed between two commits in the repository, without rename detection."""
    done = subprocess.run(
        ["git", "diff", "--name-only", "--no-renames", base, head],
        cwd=cwd,
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=False,
    )
    if done.returncode != 0:
        return None
    return done.stdout.splitlines()


def main(argv=None):
    args = sys.argv[1:] if argv is None else argv
    if len(args) != 2:
        print("usage: ci_scope.py BASE HEAD", file=sys.stderr)
        return 2
    paths = changed_paths(args[0], args[1])
    needed = True if paths is None else needs_dotnet(paths)
    print("true" if needed else "false")
    return 0


if __name__ == "__main__":
    sys.exit(main())
