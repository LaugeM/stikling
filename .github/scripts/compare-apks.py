"""Checks that two APKs are the same, byte for byte, and says where they differ when they aren't.

F-Droid builds the app from source and only publishes it with the app's own signature when its
unsigned APK matches the released one exactly, down to the compression and the order of the files.

Usage: compare-apks.py <first.apk> <second.apk>
"""
import hashlib
import pathlib
import sys
import zipfile

# What the ZIP says about a file besides its contents
FIELDS = ("date_time", "compress_type", "compress_size", "header_offset", "extra", "external_attr", "create_system")


def differences(first, second):
    """The differences between two APKs, one line each. An empty list means the same bytes."""
    if pathlib.Path(first).read_bytes() == pathlib.Path(second).read_bytes():
        return []
    with zipfile.ZipFile(first) as a, zipfile.ZipFile(second) as b:
        names_a, names_b = a.namelist(), b.namelist()
        found = [f"only in the first: {name}" for name in names_a if name not in set(names_b)]
        found += [f"only in the second: {name}" for name in names_b if name not in set(names_a)]
        if not found and names_a != names_b:
            found.append("the files come in another order")
        for name in names_a:
            if name not in set(names_b):
                continue
            one, two = a.getinfo(name), b.getinfo(name)
            if a.read(name) != b.read(name):
                found.append(f"other contents: {name} ({one.file_size} and {two.file_size} bytes)")
                continue
            # A changed file moves every file after it, so the offset is only worth a line on its own
            fields = [f for f in FIELDS if getattr(one, f) != getattr(two, f) and (f != "header_offset" or not found)]
            if fields:
                found.append(f"same contents, other {', '.join(fields)}: {name}")
    return found or ["the files are the same, but the ZIP around them differs"]


def main(first, second):
    for path in (first, second):
        print(f"{hashlib.sha256(pathlib.Path(path).read_bytes()).hexdigest()}  {path}")
    found = differences(first, second)
    if not found:
        print("The two APKs are the same.")
        return 0
    print(f"The two APKs differ in {len(found)} places:")
    print("\n".join(f"  {line}" for line in found[:50]))
    return 1


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    sys.exit(main(*sys.argv[1:]))
