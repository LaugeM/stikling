"""Tell search engines that use IndexNow, like Bing, which pages a deploy changed.

Most deploys change the app and not the pages search engines read, so the pages in the sitemap are read from the live
site before and after the deploy, and only those that read differently are sent. Pages that are new or gone are sent
too, and so is any page that couldn't be read, since nothing shows it is the same.

The key file is src/Stikling.Web/wwwroot/<KEY>.txt, which IndexNow fetches to check the key is ours. The key is public
on purpose.

Usage: python indexnow.py before <file>   Notes how the live pages read now
       python indexnow.py after <file>    Waits for the site to serve GITHUB_SHA, and sends the pages that changed, or every page
                                         when there is no such file
"""
import hashlib
import http.client
import json
import os
import pathlib
import re
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from html.parser import HTMLParser

SITE = "https://stikling.app/"
KEY = "2ecc4eee1495160682977580f99ef5b4"
NAMESPACE = {"s": "http://www.sitemaps.org/schemas/sitemap/0.9"}
NEEDED = (f"{SITE}guides/", f"{SITE}da/guides/")
ATTEMPTS = 10
PAUSE = 15  # Seconds between attempts
# No connection, an error answer, or an answer that was cut off
UNREADABLE = (OSError, http.client.HTTPException)


class Reading(HTMLParser):
    """What a search engine reads on a page: the title, description, text, links, pictures and structured data.

    The rest changes with the app and not the page, like the commit, the security policy, scripts and styles.
    """

    ATTRIBUTES = ("href", "hreflang", "src", "srcset", "data-light", "data-dark", "alt", "lang")
    META = ("description", "robots", "og:title", "og:description", "og:image")

    def __init__(self):
        super().__init__()
        self.parts, self.skipping = [], False

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag in ("script", "style"):
            self.skipping = attrs.get("type") != "application/ld+json"
        elif tag == "meta":
            name = attrs.get("name") or attrs.get("property")
            if name in self.META:
                self.parts.append(f"{name}={attrs.get('content')}")
        elif tag == "link":
            if attrs.get("rel") in ("canonical", "alternate"):
                self.parts.append(f"{attrs['rel']} {attrs.get('hreflang')}={attrs.get('href')}")
        else:
            # The tag itself counts, so text that becomes a heading is a change
            self.parts.append(tag)
            self.parts.extend(f"{name}={attrs[name]}" for name in self.ATTRIBUTES if name in attrs)

    def handle_endtag(self, tag):
        if tag in ("script", "style"):
            self.skipping = False

    def handle_data(self, data):
        text = " ".join(data.split())
        if text and not self.skipping:
            self.parts.append(text)


def fingerprint(page):
    reading = Reading()
    reading.feed(page)
    reading.close()
    return hashlib.sha256("\n".join(reading.parts).encode("utf-8")).hexdigest()


def release(page):
    """The commit a page was made from (prepare-pages.py), or None."""
    found = re.search(r'<meta name="stikling-release" content="([0-9a-f]{40})"', page)
    return found and found.group(1)


def fetch(url):
    with urllib.request.urlopen(url, timeout=30) as response:
        return response.read().decode("utf-8", "replace")


def sitemap():
    locs = ET.fromstring(fetch(f"{SITE}sitemap.xml")).findall("s:url/s:loc", NAMESPACE)
    return [loc.text.strip() for loc in locs if loc.text]


def read_pages(urls, sha=None):
    """The fingerprint of each page that could be read, and with a sha only of those made from that commit."""

    def read(url):
        try:
            page = fetch(url)
        except UNREADABLE as error:
            print(f"Couldn't read {url}: {error}")
            return None
        return fingerprint(page) if sha is None or release(page) == sha else None

    with ThreadPoolExecutor(max_workers=8) as pool:
        return {url: found for url, found in zip(urls, pool.map(read, urls)) if found}


def wait_for_sitemap(sha):
    """The sitemap's addresses once the front page serves the commit, or None. The sitemap can reach the cache later."""
    for attempt in range(1, ATTEMPTS + 1):
        try:
            served = release(fetch(SITE))
            if served != sha:
                print(f"Attempt {attempt}: the site serves {served or 'an unknown commit'}, waiting for {sha}")
            else:
                urls = sitemap()
                if all(url in urls for url in NEEDED):
                    return urls
                print(f"Attempt {attempt}: the sitemap doesn't list {' and '.join(NEEDED)} yet")
        except (*UNREADABLE, ET.ParseError) as error:
            print(f"Attempt {attempt}: couldn't read the site: {error}")
        time.sleep(PAUSE)
    return None


def wait_for_pages(urls, sha):
    """The fingerprint of each page once it serves the commit. A page can stay in the cache longer than the front page."""
    found = {}
    for attempt in range(1, ATTEMPTS + 1):
        found.update(read_pages([url for url in urls if url not in found], sha))
        if len(found) == len(urls):
            break
        print(f"Attempt {attempt}: {len(urls) - len(found)} pages don't serve {sha} yet")
        time.sleep(PAUSE)
    return found


def changed(before, urls, after):
    """The addresses to send. before has None for a page that was in the sitemap but couldn't be read."""
    gone = [url for url in before if url not in urls]
    return [url for url in urls if url not in after or after[url] != before.get(url)] + gone


def send(urls):
    body = json.dumps({
        "host": "stikling.app",
        "key": KEY,
        "keyLocation": f"{SITE}{KEY}.txt",
        "urlList": urls,
    }).encode("utf-8")
    request = urllib.request.Request(
        "https://api.indexnow.org/indexnow",
        data=body,
        headers={"Content-Type": "application/json; charset=utf-8"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            print(f"Sent {len(urls)} addresses to IndexNow, HTTP {response.status}")
    except urllib.error.HTTPError as error:
        sys.exit(f"IndexNow answered HTTP {error.code}: {error.read().decode('utf-8', 'replace')[:500]}")
    except UNREADABLE as error:
        sys.exit(f"Couldn't reach IndexNow: {error}")


def note_before(path):
    urls = sitemap()
    found = read_pages(urls)
    path.write_text(json.dumps({url: found.get(url) for url in urls}), encoding="utf-8")
    print(f"Noted how {len(found)} of {len(urls)} pages read before the deploy")


def tell(path):
    sha = os.environ["GITHUB_SHA"]
    urls = wait_for_sitemap(sha)
    if urls is None:
        print("The site never served this commit's sitemap, so nothing is sent.")
        return
    if not path.is_file():
        print("There is no note of how the pages read before the deploy, so every page is sent.")
        to_send = urls
    else:
        before = json.loads(path.read_text(encoding="utf-8"))
        to_send = changed(before, urls, wait_for_pages(urls, sha))
    if not to_send:
        print(f"None of the {len(urls)} pages changed, so nothing is sent.")
        return
    if not all(url.startswith(SITE) for url in to_send):
        print(f"Some addresses are outside {SITE}, so nothing is sent.")
        return
    print("\n".join(to_send))
    send(to_send)


def main(argv):
    if len(argv) == 3 and argv[1] == "before":
        note_before(pathlib.Path(argv[2]))
    elif len(argv) == 3 and argv[1] == "after":
        tell(pathlib.Path(argv[2]))
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv)
