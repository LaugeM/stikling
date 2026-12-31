"""Prepare a published Blazor WebAssembly app for GitHub Pages.

The <base href> in index.html has to match where the site is served from: "/" on its own
domain, or the repository's subfolder on https://<user>.github.io/<repo>/. Changing index.html
also changes its SHA-256 hash, and the PWA service worker refuses to cache files whose
hash doesn't match service-worker-assets.js, so the hash is updated there too (and for sitemap.xml).

It also writes the pages search engines and AI tools read without running the app. For each ready language
(English at the root, the others under /<code>/, like /da/) that is the front page, help.html, privacy.html,
deletion.html, light-map.html, cabinet.html, the list of guides in guides/index.html and each guide in guides/<id>.html,
made from the folder tools/static-pages/render.cs renders them to. Every page links to the same page in the other
languages, and the sitemap lists them all. llms.txt is the short description of Stikling next to this script, and llms-full.txt adds
the English Help to it.

Usage: python prepare-pages.py <wwwroot dir> <base path, e.g. / or /stikling/> <rendered pages dir>
"""
import base64
import hashlib
import html as htmllib
import json
import os
import pathlib
import re
import sys
from html.parser import HTMLParser

SITE = "https://stikling.app/"
PAGES = ("help", "privacy", "deletion", "light-map", "cabinet")
# Pages that are tools and not reading. Each has a script that runs it without the app, and data on what it is.
TOOLS = {"light-map": "js/cabinet/lightmap-page.js", "cabinet": "js/cabinet/cabinet-page.js"}
# The list of guides is a folder's index page, since the guides are in a folder of the same name. GitHub Pages sends
# /guides on to /guides/, so that is the address every link and the sitemap use.
GUIDES = "guides/"

# Set by main() from its arguments, and read by the functions below
root = None
template = ""
languages = []
codes = []
texts = {}
guides = {}  # The guides of each language, as tools/static-pages/render.cs lists them in guides.json
CLERK = API = ""


def prefix(code):
    return "" if code == "en" else f"{code}/"


# The address of a page, relative to the base href. name is "" for the front page, else help, privacy, deletion, light-map,
# cabinet, guides/ or guides/<id>.
def local_href(code, name):
    return (prefix(code) + name) or "."


def full_url(code, name):
    return SITE + prefix(code) + name


# The HTML Blazor renders writes every character outside ASCII as &#xE5;. Plain characters are easier to read
# in the source of the page, and in the text llms.txt is made from.
def plain_characters(text):
    return re.sub(
        r"&#x([0-9A-Fa-f]+);",
        lambda m: chr(int(m.group(1), 16)) if int(m.group(1), 16) > 0xA0 else m.group(0),
        text,
    )


# The pages that are served as plain HTML, by name, in the order the sitemap lists them
def static_names():
    return ["", *PAGES, GUIDES, *(GUIDES + guide["id"] for guide in guides["en"])]


# The page a link in the app goes to, as the name of a page served as plain HTML and the #topic after it, or None
# when it goes to a page that only the app has, like Settings
def static_target(href):
    path, mark, topic = href.partition("#")
    path = re.sub(r"^\./", "", path)
    if path in ("", "."):
        name = ""
    elif path in ("guides", GUIDES):
        name = GUIDES
    elif path in static_names():
        name = path
    else:
        return None
    return name, mark + topic


# Links to the pages served as plain HTML stay in the language of the page. A link to a page only the app has, like
# Settings or Pots, would find nothing here, so it is left as its text. Links to other sites and to a topic on the
# same page stay as they are.
def static_links(text, code):
    def link(match):
        href = re.search(r'\shref="([^"]*)"', match.group("attrs"))
        if not href:
            return match.group(0)
        value = htmllib.unescape(href.group(1))
        if "://" in value or value.startswith(("mailto:", "#")):
            return match.group(0)
        target = static_target(value)
        if target is None:
            return match.group("text")
        name, topic = target
        new = attribute(local_href(code, name) + topic)
        return match.group(0).replace(href.group(0), f' href="{new}"', 1)

    return re.sub(r"<a\b(?P<attrs>[^>]*)>(?P<text>.*?)</a>", link, text, flags=re.S)


# Visitors from a search land on the static pages, so a link back to Settings means nothing to them yet. A guide
# keeps its link back to the list of guides.
def strip_back_link(text):
    return re.sub(r'\s*<a class="back-link"[^>]*>.*?</a>', "", text, count=1, flags=re.S)


# Puts value between the two groups of the pattern, once
def fill(pattern, value, page, flags=0):
    page, count = re.subn(pattern, lambda m: m.group(1) + value + m.group(2), page, count=1, flags=flags)
    if count != 1:
        sys.exit(f"Expected exactly one match for {pattern} in index.html")
    return page


def attribute(value):
    return htmllib.escape(value, quote=True)


def element_text(value):
    return htmllib.escape(value, quote=False)


# The links to the same page in the other languages, like <a href="da/help" hreflang="da" lang="da">Dansk</a>
def language_links(code, name):
    links = "".join(
        f'<a href="{local_href(other["code"], name)}" hreflang="{other["code"]}" lang="{other["code"]}">{htmllib.escape(other["name"])}</a>'
        for other in languages
        if other["code"] != code
    )
    return f'<p class="language-links">{links}</p>' if links else ""


# One hidden bar for each other language, like "Se siden på dansk", in that language and linking to the same page. The
# script in language.js shows the one that matches the browser's language, when no language has been chosen. Nothing
# redirects, so the person decides.
def language_suggestions(code, name):
    return "".join(
        f'<p class="language-suggest" lang="{other["code"]}" data-lang="{other["code"]}" hidden>'
        f'<a href="{local_href(other["code"], name)}" hreflang="{other["code"]}">'
        f'{htmllib.escape(texts[other["code"]]["languageSuggest"])}</a></p>'
        for other in languages
        if other["code"] != code
    )


def structured_data(code, url, description):
    data = {
        "@context": "https://schema.org",
        "@graph": [
            {
                "@type": "WebSite",
                "name": "Stikling",
                "url": SITE,
                "inLanguage": codes,
            },
            {
                "@type": "WebApplication",
                "name": "Stikling",
                "url": url,
                "description": description,
                "inLanguage": code,
                "availableLanguage": codes,
                "sameAs": ["https://github.com/LaugeM/stikling"],
                "applicationCategory": "LifestyleApplication",
                "operatingSystem": "Any",
                "browserRequirements": "Requires JavaScript",
                "image": SITE + "img/preview.png",
                "isAccessibleForFree": True,
                "offers": {"@type": "Offer", "price": "0", "priceCurrency": "EUR"},
            },
        ],
    }
    return json_ld(data)


def json_ld(data):
    encoded = json.dumps(data, ensure_ascii=False).replace("<", "\\u003c")
    return f'<script type="application/ld+json">{encoded}</script>'


# A tool people can use on the page itself, and the script that runs it
def tool(code, url, title, description, script):
    data = {
        "@context": "https://schema.org",
        "@type": "WebApplication",
        "name": title,
        "url": url,
        "description": description,
        "inLanguage": code,
        "applicationCategory": "UtilitiesApplication",
        "operatingSystem": "Any",
        "browserRequirements": "Requires JavaScript",
        "isAccessibleForFree": True,
        "offers": {"@type": "Offer", "price": "0", "priceCurrency": "EUR"},
        "isPartOf": {"@type": "WebSite", "name": "Stikling", "url": SITE},
    }
    return f'{json_ld(data)}\n    <script type="module" src="{script}"></script>'


# A guide is an article. It has no HowTo or FAQPage data, which search engines no longer show for sites like this.
def article(code, url, guide):
    return json_ld({
        "@context": "https://schema.org",
        "@type": "Article",
        "headline": guide["headline"],
        "description": guide["description"],
        "inLanguage": code,
        "image": SITE + (guide["image"]["file"] if guide["image"] else "img/preview.png"),
        "mainEntityOfPage": {"@type": "WebPage", "@id": url},
        "author": {"@type": "Organization", "name": "Stikling", "url": SITE},
        "publisher": {
            "@type": "Organization",
            "name": "Stikling",
            "url": SITE,
            "logo": {"@type": "ImageObject", "url": SITE + "icon-192.png"},
        },
    })


# One page of the site: the template with a language's head tags, shell text and hreflang links. name is "" for
# the front page. The 404 shell uses the English front page's head with no rendered body. data is the structured
# data of a page other than the front page, which gets its own. image is the picture link previews show, as
# tools/static-pages/render.cs lists it in guides.json, or None for the picture of the app.
def make_page(code, name, title, description, body, data="", image=None):
    text = texts[code]
    url = full_url(code, name)
    page = template.replace('<html lang="en">', f'<html lang="{code}">', 1)
    page = fill(r"(<title>).*?(</title>)", element_text(title), page, flags=re.S)

    # Its own address, title and description, also for link previews, which go by og:url
    page = fill(r'(<link rel="canonical" href=")[^"]*(" />)', url, page)
    alternates = "".join(f'\n    <link rel="alternate" hreflang="{c}" href="{full_url(c, name)}" />' for c in codes)
    alternates += f'\n    <link rel="alternate" hreflang="x-default" href="{full_url("en", name)}" />'
    canonical = f'<link rel="canonical" href="{url}" />'
    page = page.replace(canonical, canonical + alternates, 1)
    page = fill(r'(<meta property="og:url" content=")[^"]*(" />)', url, page)
    page = fill(r'(<meta property="og:title" content=")[^"]*(" />)', attribute(title), page)
    page = fill(r'(<meta name="description" content=")[^"]*(" />)', attribute(description), page)
    page = fill(r'(<meta property="og:description" content=")[^"]*(" />)', attribute(description), page)
    if image:
        page = fill(r'(<meta property="og:image" content=")[^"]*(" />)', attribute(SITE + image["file"]), page)
        page = fill(r'(<meta property="og:image:width" content=")[^"]*(" />)', str(image["width"]), page)
        page = fill(r'(<meta property="og:image:height" content=")[^"]*(" />)', str(image["height"]), page)
    page = fill(r'(<meta property="og:image:alt" content=")[^"]*(" />)', attribute(image["alt"] if image else text["ogImageAlt"]), page)

    # The text around the app: the icon while it starts, and the bar when something fails
    page = fill(r'(<div class="intro-quiet"><img [^>]*?alt=")[^"]*(")', attribute(text["shellStarting"]), page)
    page = fill(r'(<p class="intro-quiet-text">)[^<]*(</p>)', element_text(text["shellOpening"]), page)
    page = fill(r'(<div class="error-ui-body">\s*<span>)[^<]*(</span>)', element_text(text["shellError"]), page)
    page = fill(r'(class="reload btn btn-primary btn-sm">)[^<]*(</a>)', element_text(text["shellReload"]), page)
    page = fill(r'(class="dismiss btn btn-link btn-sm">)[^<]*(</button>)', element_text(text["shellClose"]), page)

    page = fill(r'(<p class="start-failed-text">)[^<]*(</p>)', element_text(text["shellStartFailed"]), page)
    page = fill(r'(<p class="start-unsupported-text">)[^<]*(</p>)', element_text(text["shellUnsupported"]), page)
    page = fill(r'(class="start-failed-retry">)[^<]*(</button>)', element_text(text["shellTryAgain"]), page)

    # The version, the full commit. The deploy reads it from the live front page to see which commit the site serves.
    page = fill(r'(<meta name="stikling-release" content=")[^"]*(" />)', attribute(os.environ.get("GITHUB_SHA", "")), page)

    # The shell text of every language, so the icon and the error bar follow the language the person uses. The
    # static pages also start the app for returning visitors.
    shell = {
        c: {key[len("shell"):].lower(): value for key, value in texts[c].items() if key.startswith("shell")}
        for c in codes
    }
    page = fill(r'(<script type="application/json" id="shell-text">)[^<]*(</script>)',
                json.dumps(shell, ensure_ascii=False).replace("</", "<\\/"), page)

    front = name == "" and body is not None
    page = page.replace("<!-- structured data -->", structured_data(code, url, description) if front else data)
    if body is not None:
        if not (name.startswith(GUIDES) and name != GUIDES):
            body = strip_back_link(body)
        body = static_links(plain_characters(body), code)
    if front:
        # Only the front page has its own styles. Load the app's in the background until the app opens.
        page = page.replace('<link rel="stylesheet"', '<link rel="stylesheet" media="print"')
        # The other languages go in the footer.
        body = body.replace("</footer>", language_links(code, name) + "</footer>", 1)
        # The intro says which language it is in, since the <html> element can say another once a language is in use.
        # The bars come first, at the top of the page.
        body, count = re.subn(r'<div class="intro" id="intro">',
                              lambda m: f'<div class="intro" id="intro" lang="{code}">' + language_suggestions(code, name),
                              body, count=1)
        if count != 1:
            sys.exit("Expected the intro element in front.html")
        page, count = re.subn(r"<!-- intro:.*?<!-- /intro -->", lambda m: body, page, count=1, flags=re.S)
        if count != 1:
            sys.exit("Expected exactly one <!-- intro: --> ... <!-- /intro --> block in index.html")
    else:
        page, count = re.subn(r"\s*<!-- intro:.*?<!-- /intro -->", "", page, flags=re.S)
        if count != 1:
            sys.exit("Expected exactly one <!-- intro: --> ... <!-- /intro --> block in index.html")
        if body is None:
            return page  # The 404 shell keeps the opening icon in #app.
        # Pages serves name.html for /name. On a first visit the reader stays on this page.
        home = local_href(code, "")
        main = (
            f'\n<main class="static-page" lang="{code}">\n{language_suggestions(code, name)}'
            f'<header class="static-header"><a class="intro-brand" href="{home}">'
            '<img src="icon-192.png" alt="" width="32" height="32" />Stikling</a>'
            f'<div class="static-actions"><a class="btn btn-outline-primary" href="{home}#open">'
            f'{element_text(text["openButton"])}</a>{language_links(code, name)}</div></header>\n'
            f'{body}</main>\n'
        )
        page, count = re.subn(
            r'(<div id="app">).*?(</div>\s*<div id="blazor-error-ui"[^>]*>)',
            lambda m: m.group(1) + main + m.group(2),
            page,
            count=1,
            flags=re.S,
        )
        if count != 1:
            sys.exit('Expected exactly one <div id="app"> in index.html')
    return page


# The Content Security Policy every page gets, as a meta tag since GitHub Pages can't send headers. It lists the
# origins the app talks to and a hash of each inline script, so a script someone manages to put in the page doesn't run.
# A meta tag can't set frame-ancestors or report violations; that needs a server in front of Pages.
def origin(address):
    match = re.match(r"https://(?:[^@/]*@)?([^/]+)", address or "")
    if not match:
        sys.exit(f"Expected an https address in appsettings.Production.json: {address}")
    return "https://" + match.group(1)


# Clerk's bot check on sign-up runs in a Cloudflare Turnstile frame
TURNSTILE = "https://challenges.cloudflare.com"
# Google's sign-in for the Photos picker (googlephotos.js), its API, and the photos it hands out
GOOGLE_SIGN_IN = "https://accounts.google.com/gsi/"
GOOGLE_PHOTOS = "https://photospicker.googleapis.com https://www.googleapis.com https://*.googleusercontent.com"
PLANTNET = "https://my-api.plantnet.org"
# The public pages of share links (shareDomain in infra/main.bicepparam). Compare shows a friend's cover photos from there.
SHARE = "https://share.stikling.app"


def sha256(text):
    return "'sha256-" + base64.b64encode(hashlib.sha256(text.encode("utf-8")).digest()).decode() + "'"


# The inline scripts the browser runs. JSON and structured data aren't run, but an import map is checked like a script.
def inline_scripts(page):
    for match in re.finditer(r"<script(?P<attrs>[^>]*)>(?P<body>.*?)</script>", page, flags=re.S):
        attrs = match.group("attrs")
        if "src=" in attrs:
            continue
        kind = re.search(r'type="([^"]*)"', attrs)
        if kind and kind.group(1) not in ("importmap", "module", "text/javascript"):
            continue
        yield match.group("body")


def content_security_policy(page):
    scripts = " ".join(sorted({sha256(body) for body in inline_scripts(page)}))
    directives = [
        "default-src 'self'",
        # .NET runs as WebAssembly. 'unsafe-eval' is for h264-mp4-encoder, the time-lapse encoder for browsers without
        # WebCodecs like Firefox on Android, whose Emscripten bindings are made with new Function.
        f"script-src 'self' 'wasm-unsafe-eval' 'unsafe-eval' {scripts} "
        f"{CLERK} {TURNSTILE} {GOOGLE_SIGN_IN}client",
        # Blazor, Clerk and the app set styles on elements
        f"style-src 'self' 'unsafe-inline' {GOOGLE_SIGN_IN}style",
        # The API serves the photos of a plant someone sent (Received), the share host a friend's covers (Compare)
        f"img-src 'self' data: blob: https://img.clerk.com {API} {SHARE}",
        "font-src 'self' data:",
        "media-src 'self' blob:",
        f"connect-src 'self' {API} {CLERK} {PLANTNET} {GOOGLE_PHOTOS} {GOOGLE_SIGN_IN}",
        f"frame-src {TURNSTILE} {GOOGLE_SIGN_IN}",
        "worker-src 'self' blob:",
        "manifest-src 'self'",
        "object-src 'none'",
        "base-uri 'self'",
        "form-action 'self'",
    ]
    return "; ".join(directives)


# The tag goes first in <head>, so it covers everything after it
def with_policy(page):
    tag = f'<meta http-equiv="Content-Security-Policy" content="{content_security_policy(page)}" />'
    page, count = re.subn(r'(<meta charset="utf-8" />)', lambda m: m.group(1) + "\n    " + tag, page, count=1)
    if count != 1:
        sys.exit('Expected exactly one <meta charset="utf-8" /> in index.html')
    return page


# A name ending in / is a folder, served from its index.html
def write_page(code, name, page):
    page = with_policy(page)
    path = root / prefix(code) / (name + "index.html" if name == "" or name.endswith("/") else f"{name}.html")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(page, encoding="utf-8", newline="\n")


# Elements that never have an end tag, so they don't open anything a skipped part has to wait to close
VOID_TAGS = {"area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr"}


# Where a link in the English Help page goes, as a full address. A link to a topic on the page itself ("#watering")
# goes to that topic on the Help page, not to the front page. The links have been through static_links, so the
# rest go to pages served as plain HTML.
def help_link(href):
    href = href or ""
    if "://" in href or href.startswith("mailto:"):
        return href
    if href.startswith("#"):
        return f"{SITE}help{href}"
    href = re.sub(r"^\./", "", href)
    return SITE + ("" if href == "." else href.lstrip("/"))


class Markdown(HTMLParser):
    """The Help page as Markdown for llms-full.txt: topics and their headings as headings, each question in bold over its answer."""

    def __init__(self):
        super().__init__()
        self.out, self.href, self.skip = [], None, 0

    # Left out: the page title, the line under it and the links to each topic
    def skipped(self, tag, attrs):
        return tag in ("h1", "nav") or (tag == "p" and attrs.get("class") == "help-intro")

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if self.skip or self.skipped(tag, attrs):
            self.skip += tag not in VOID_TAGS
            return
        if tag == "h2":
            self.out.append("\n\n### ")
        elif tag == "h3":
            self.out.append("\n\n#### ")
        elif tag == "summary":
            self.out.append("\n\n**")
        elif tag == "p":
            self.out.append("\n\n")
        elif tag == "li":
            self.out.append("\n- ")
        elif tag == "em":
            self.out.append("*")
        elif tag == "a":
            self.href = attrs.get("href") or ""
            self.out.append("[")

    def handle_endtag(self, tag):
        # A self-closing <br /> comes here too, and closes nothing
        if tag in VOID_TAGS:
            return
        if self.skip:
            self.skip -= 1
        elif tag == "summary":
            self.out.append("**")
        elif tag == "em":
            self.out.append("*")
        elif tag == "a" and self.href is not None:
            self.out.append(f"]({help_link(self.href)})")
            self.href = None

    def handle_data(self, data):
        if not self.skip:
            self.out.append(re.sub(r"\s+", " ", data))

    def text(self):
        text = "".join(self.out)
        text = re.sub(r"[ \t]+\n", "\n", text)
        text = re.sub(r"\n[ \t]+", "\n", text)
        text = re.sub(r"\[\s+", "[", text)
        return re.sub(r"\n{3,}", "\n\n", text).strip() + "\n"


# The only hidden files and folders the site may have. deploy.yml uploads every hidden one, for the Android app's
# App Link in /.well-known/assetlinks.json, so anything else that starts with a dot would be published too.
HIDDEN = {".nojekyll", ".well-known"}


def check_hidden(root):
    """Stops the build when the App Link file is missing or the site has another hidden file or folder."""
    if not (root / ".well-known" / "assetlinks.json").is_file():
        sys.exit("The site has no .well-known/assetlinks.json, which the Android app's App Link needs")
    stray = sorted(path.relative_to(root).as_posix() for path in root.rglob(".*") if path.relative_to(root).as_posix() not in HIDDEN)
    if stray:
        sys.exit(f"These hidden files would be published with the site: {', '.join(stray)}")


def main(argv):
    global root, template, languages, codes, texts, guides, CLERK, API

    root = pathlib.Path(argv[1])
    base_path = argv[2]
    rendered = pathlib.Path(argv[3])
    if not (base_path.startswith("/") and base_path.endswith("/")):
        sys.exit(f"Base path must start and end with '/': {base_path}")

    index = root / "index.html"
    template = index.read_text(encoding="utf-8")
    template, count = re.subn(r'<base href="[^"]*"\s*/>', f'<base href="{base_path}" />', template)
    if count != 1:
        sys.exit("Expected exactly one <base href> tag in index.html")

    # The languages that are ready, in the order the app lists them. English is the one at the root.
    languages = json.loads((rendered / "languages.json").read_text(encoding="utf-8"))
    codes = [language["code"] for language in languages]
    if "en" not in codes:
        sys.exit("languages.json has no English")
    texts = {code: json.loads((rendered / code / "text.json").read_text(encoding="utf-8")) for code in codes}
    guides = {code: json.loads((rendered / code / "guides.json").read_text(encoding="utf-8")) for code in codes}

    settings = json.loads((root / "appsettings.Production.json").read_text(encoding="utf-8"))
    CLERK = origin(settings["Clerk"]["FrontendApi"])
    API = origin(settings["Api"]["Address"])

    # The front page and the static pages, in each language. Help and Privacy are rendered from the app's own
    # pages by tools/static-pages/render.cs, and so is the page on deleting your data, which Facebook's data deletion
    # setting links to. Privacy is linked from Google's, Facebook's and Discord's sign-in setup.
    for code in codes:
        text = texts[code]
        front = (rendered / code / "front.html").read_text(encoding="utf-8")
        write_page(code, "", make_page(code, "", text["title"], text["description"], front))
        for name in PAGES:
            body = (rendered / code / f"{name}.html").read_text(encoding="utf-8")
            title, description = text[name + "Title"], text[name + "Description"]
            data = tool(code, full_url(code, name), title, description, TOOLS[name]) if name in TOOLS else ""
            write_page(code, name, make_page(code, name, f"{title} · Stikling", description, body, data))

        # The guides, rendered from the app's own pages. Each has a title written for search results.
        body = (rendered / code / "guides.html").read_text(encoding="utf-8")
        write_page(code, GUIDES, make_page(code, GUIDES, f'{text["guidesTitle"]} · Stikling', text["guidesDescription"], body))
        for guide in guides[code]:
            name = GUIDES + guide["id"]
            body = (rendered / code / "guides" / f'{guide["id"]}.html').read_text(encoding="utf-8")
            data = article(code, full_url(code, name), guide)
            write_page(code, name, make_page(code, name, f'{guide["title"]} · Stikling', guide["description"], body, data, guide["image"]))

    # Every page of the site, in every language
    sitemap = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        "<!-- The pages that are served as plain HTML (see .github/scripts/prepare-pages.py), in every language that is ready. "
        "Every other path loads the app. -->\n"
        '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'
        + "".join(f"  <url><loc>{full_url(code, name)}</loc></url>\n" for code in codes for name in static_names())
        + "</urlset>\n"
    )
    (root / "sitemap.xml").write_text(sitemap, encoding="utf-8", newline="\n")

    # Keep the service worker's integrity check happy for the files changed above
    manifest = root / "service-worker-assets.js"
    manifest_text = manifest.read_text(encoding="utf-8")
    for name in ("index.html", "sitemap.xml"):
        digest = base64.b64encode(hashlib.sha256((root / name).read_bytes()).digest()).decode()
        manifest_text, count = re.subn(
            r'("hash":\s*")sha256-[^"]+(",\s*"url":\s*"' + re.escape(name) + '")',
            lambda m: f"{m.group(1)}sha256-{digest}{m.group(2)}",
            manifest_text,
        )
        if count != 1:
            sys.exit(f"Expected exactly one {name} entry in service-worker-assets.js")
    manifest.write_text(manifest_text, encoding="utf-8", newline="\n")

    # The pre-compressed copies would still contain the old files; Pages doesn't need them
    for name in ("index.html", "sitemap.xml"):
        for stale in (f"{name}.gz", f"{name}.br"):
            (root / stale).unlink(missing_ok=True)

    # GitHub Pages serves 404.html for unknown paths, which lets deep links like /plants load the app. It answers
    # with a 404, so search engines leave those paths out, and the pages above that should be found get their own file.
    text = texts["en"]
    write_page("en", "404", make_page("en", "", text["title"], text["description"], None))

    # What Stikling is, for AI tools that read llms.txt (llmstxt.org). It stays in English and is kept short, with the
    # guides listed by hand next to this script. llms-full.txt adds every answer from the English Help page, so those
    # stay in step with the app.
    llms = (pathlib.Path(__file__).parent / "llms.txt").read_text(encoding="utf-8")
    missing = [guide["id"] for guide in guides["en"] if f'({full_url("en", GUIDES + guide["id"])})' not in llms]
    if missing:
        sys.exit(f"Add these guides to .github/scripts/llms.txt: {', '.join(missing)}")
    (root / "llms.txt").write_text(llms, encoding="utf-8", newline="\n")
    parser = Markdown()
    parser.feed(static_links(strip_back_link((rendered / "en" / "help.html").read_text(encoding="utf-8")), "en"))
    (root / "llms-full.txt").write_text(llms + "\n## Help\n\n" + parser.text(), encoding="utf-8", newline="\n")

    # Stop Jekyll from hiding folders that start with an underscore (_framework)
    (root / ".nojekyll").touch()

    check_hidden(root)

    print(f"Prepared {root} for base path {base_path}")


if __name__ == "__main__":
    main(sys.argv)
