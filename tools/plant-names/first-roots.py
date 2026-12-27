"""Build the file of cited times to first roots without fetching anything."""

import json
from pathlib import Path
from urllib.parse import urlsplit

HERE = Path(__file__).resolve().parent
OUTPUT = HERE.parents[1] / "src/Stikling.Web/wwwroot/data/first-roots.json"


def build(lines):
    rows = []
    seen = set()
    for line in lines:
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        genus, species, medium, start, end, source, url = map(str.strip, line.split("|"))
        key = genus.casefold(), species.casefold(), medium, url
        link = urlsplit(url)
        if (not genus or not species or not source or medium not in {"Water", "Soil", "Perlite"}
                or not 0 < int(start) <= int(end) or link.scheme != "https" or not link.hostname
                or key in seen):
            raise ValueError(f"Invalid or duplicate estimate: {line}")
        seen.add(key)
        rows.append(dict(genus=genus, species=species, medium=medium, earliest=int(start),
                         latest=int(end), source=source, url=url))
    return json.dumps(rows, ensure_ascii=False, indent=2) + "\n"


if __name__ == "__main__":
    OUTPUT.write_text(build((HERE / "first-roots.txt").read_text(encoding="utf-8").splitlines()),
                      encoding="utf-8", newline="\n")
