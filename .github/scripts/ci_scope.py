"""Decides whether a pull request's changed files need the .NET, Bicep and Docker checks in deploy.yml.

Only files matching the strict Android and Markdown allowlist skip the .NET steps. Anything else,
including docs/dev/always-wrong.*.txt, golden vectors, workflows, scripts, or an empty/unreadable diff,
runs the full build and tests.

The same way it decides whether the changes can change the web app, which is what a pull request gets a
preview of on Cloudflare Pages.
"""
import fnmatch
import re
import subprocess
import sys

SKIP_DOTNET = re.compile(r"^(android/|tools/phone/|docs/.*\.md$|[^/]+\.md$)")

# The changed paths that give a pull request a preview of the web app. preview.yml has the same list as
# the paths of the job that deletes the preview when the pull request is closed.
PREVIEW_PATHS = (
    "src/Stikling.Web/**",
    "src/Stikling.Core/**",
    "tools/static-pages/**",
    ".github/workflows/deploy.yml",
    ".github/workflows/preview.yml",
    ".github/scripts/prepare-pages.py",
    ".github/scripts/prepare-preview.py",
    ".github/scripts/preview-comment.py",
    ".github/scripts/llms.txt",
    "global.json",
    "Directory.Build.props",
)


def needs_dotnet(paths):
    """Returns True unless every changed path is a known Android-only or Markdown-only file."""
    cleaned = [p.strip().replace("\\", "/") for p in paths if p and p.strip()]
    if not cleaned:
        return True
    return any(not SKIP_DOTNET.match(path) for path in cleaned)


def needs_preview(paths):
    """Returns True when a changed path can change the web app or the preview made from it."""
    cleaned = [p.strip().replace("\\", "/") for p in paths if p and p.strip()]
    if not cleaned:
        return False
    return any(fnmatch.fnmatchcase(path, pattern) for path in cleaned for pattern in PREVIEW_PATHS)


def changed_paths(base, head, cwd=None):
    """Files changed between two commits in the repository, without rename detection."""
    done = subprocess.run(
        ["git", "-c", "core.quotePath=false", "diff", "--name-only", "--no-renames", base, head],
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
    mode = "dotnet"
    if args[:1] == ["--preview"]:
        mode, args = "preview", args[1:]
    if len(args) != 2:
        print("usage: ci_scope.py [--preview] BASE HEAD", file=sys.stderr)
        return 2
    paths = changed_paths(args[0], args[1])
    if mode == "preview":
        needed = False if paths is None else needs_preview(paths)
    else:
        needed = True if paths is None else needs_dotnet(paths)
    print("true" if needed else "false")
    return 0


if __name__ == "__main__":
    sys.exit(main())
