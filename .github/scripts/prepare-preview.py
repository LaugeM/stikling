"""Turns a site that prepare-pages.py has prepared into a preview of a pull request.

A preview must never reach real accounts or data, so it gets empty settings. The app then doesn't offer signing in,
sync or Google Photos, as on any copy without those settings. It also gets the service worker used in development,
which keeps no copy of the app, so a reload always shows the newest version of the pull request.

Usage: python prepare-preview.py <wwwroot dir>
"""
import pathlib
import shutil
import sys

WORKER = pathlib.Path(__file__).resolve().parents[2] / "src/Stikling.Web/wwwroot/service-worker.js"


def main(argv):
    root = pathlib.Path(argv[1])
    settings = root / "appsettings.Production.json"
    if not settings.is_file():
        sys.exit(f"{settings} is missing, so the preview could be using other settings")
    for path in root.glob("appsettings*.json"):
        path.write_text("{}\n", encoding="utf-8")
    shutil.copyfile(WORKER, root / "service-worker.js")

    # The pre-compressed copies still hold the old files, and Cloudflare compresses by itself
    for pattern in ("*.br", "*.gz"):
        for path in root.rglob(pattern):
            path.unlink()

    # Cloudflare Pages reads this file. Search engines should only find stikling.app.
    (root / "_headers").write_text("/*\n  X-Robots-Tag: noindex\n", encoding="utf-8", newline="\n")
    print(f"Prepared {root} as a preview")


if __name__ == "__main__":
    main(sys.argv)
