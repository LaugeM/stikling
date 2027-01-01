"""Tests for the Python scripts in the repository. Run from the repository root with: python -m unittest"""
import base64
import contextlib
import hashlib
import http.client
import importlib.util
import io
import json
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from unittest import mock

ROOT = pathlib.Path(__file__).resolve().parents[2]


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, ROOT / path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


pages = load("prepare_pages", ".github/scripts/prepare-pages.py")
preview = load("prepare_preview", ".github/scripts/prepare-preview.py")
comments = load("preview_comment", ".github/scripts/preview-comment.py")
merge = load("merge_keep_both", "tools/git/merge-keep-both.py")
phone = load("phone", "tools/phone/phone.py")
authors = load("check_commit_authors", ".github/scripts/check-commit-authors.py")
apks = load("compare_apks", ".github/scripts/compare-apks.py")
indexnow = load("indexnow", ".github/scripts/indexnow.py")

# The guides llms.txt links to, which prepare-pages.py requires to be listed there
GUIDE_IDS = re.findall(
    r"\(https://stikling\.app/guides/([a-z-]+)\)",
    (ROOT / ".github" / "scripts" / "llms.txt").read_text(encoding="utf-8"),
)
assert len(GUIDE_IDS) == 21, f"Expected 21 guides in llms.txt, found {len(GUIDE_IDS)}"


def markdown(html):
    parser = pages.Markdown()
    parser.feed(html)
    return parser.text()


class HelpAsMarkdown(unittest.TestCase):
    def test_a_question_is_bold_over_its_answer(self):
        text = markdown("<h2>Watering</h2><details><summary>How often?</summary><p>When it is dry.</p></details>")
        self.assertEqual("### Watering\n\n**How often?**\n\nWhen it is dry.\n", text)

    def test_a_heading_inside_a_topic_is_one_level_down(self):
        text = markdown("<h2>Care</h2><h3>Reminders</h3><details><summary>How?</summary><p>Like this.</p></details>")
        self.assertEqual("### Care\n\n#### Reminders\n\n**How?**\n\nLike this.\n", text)

    def test_the_title_and_topic_links_are_left_out(self):
        text = markdown('<h1>Help</h1><p class="help-intro">Intro</p><nav><a href="#a">A</a></nav><p>Kept</p>')
        self.assertEqual("Kept\n", text)

    def test_a_void_tag_inside_a_skipped_part_does_not_keep_skipping(self):
        text = markdown('<nav>One<hr>two<input type="text"><wbr></nav><p>After</p>')
        self.assertEqual("After\n", text)

    def test_a_self_closing_tag_inside_a_skipped_part_does_not_end_it_early(self):
        text = markdown('<nav><span>One<br />two</span>three</nav><p>After</p>')
        self.assertEqual("After\n", text)

    def test_a_link_to_a_topic_goes_to_the_help_page(self):
        text = markdown('<p>See <a href="#photos">photos</a>.</p>')
        self.assertEqual("See [photos](https://stikling.app/help#photos).\n", text)

    def test_links_to_other_pages_and_sites(self):
        self.assertEqual("https://stikling.app/privacy", pages.help_link("privacy"))
        self.assertEqual("https://stikling.app/privacy#photos", pages.help_link("./privacy#photos"))
        self.assertEqual("https://stikling.app/", pages.help_link("."))
        self.assertEqual("https://stikling.app/", pages.help_link(""))
        self.assertEqual("https://example.org/a", pages.help_link("https://example.org/a"))
        self.assertEqual("mailto:support@stikling.app", pages.help_link("mailto:support@stikling.app"))

    def test_a_link_without_an_address(self):
        self.assertEqual("[here](https://stikling.app/)\n", markdown("<a href>here</a>"))


class PageHelpers(unittest.TestCase):
    def test_origin_keeps_only_scheme_and_host(self):
        self.assertEqual("https://api.stikling.app", pages.origin("https://api.stikling.app/v1/"))
        self.assertEqual("https://clerk.example.com", pages.origin("https://user@clerk.example.com/path"))

    def test_origin_refuses_an_address_that_is_not_https(self):
        with self.assertRaises(SystemExit):
            pages.origin("http://localhost:5180")

    def test_only_scripts_the_browser_runs_are_hashed(self):
        page = (
            '<script>run()</script><script type="module">mod()</script>'
            '<script type="application/json">{}</script><script src="a.js"></script>'
            '<script type="application/ld+json">{}</script>'
        )
        self.assertEqual(["run()", "mod()"], list(pages.inline_scripts(page)))

    def test_static_links_keep_pages_in_the_language_and_leave_app_only_links_as_text(self):
        old_guides = pages.guides
        pages.guides = {"en": [{"id": "thrips"}]}
        self.addCleanup(setattr, pages, "guides", old_guides)
        text = (
            '<a href="help#a">h</a><a href="privacy">p</a><a href=".">f</a><a href="guides">g</a>'
            '<a href="guides/thrips">t</a><a href="settings">s</a><a href="#x">x</a><a href="https://e.org">e</a>'
        )
        self.assertEqual(
            '<a href="da/help#a">h</a><a href="da/privacy">p</a><a href="da/">f</a><a href="da/guides/">g</a>'
            '<a href="da/guides/thrips">t</a>s<a href="#x">x</a><a href="https://e.org">e</a>',
            pages.static_links(text, "da"),
        )
        self.assertEqual(
            '<a href="help#a">h</a><a href="privacy">p</a><a href=".">f</a><a href="guides/">g</a>'
            '<a href="guides/thrips">t</a>s<a href="#x">x</a><a href="https://e.org">e</a>',
            pages.static_links(text, "en"),
        )

    def test_plain_characters_leaves_ascii_entities(self):
        self.assertEqual("å &#x3C;", pages.plain_characters("&#xE5; &#x3C;"))


def resx(*entries, tail="</root>\n"):
    body = "".join(f'  <data name="{name}" xml:space="preserve">\n    <value>{value}</value>\n  </data>\n' for name, value in entries)
    return '<?xml version="1.0" encoding="utf-8"?>\n<root>\n' + body + tail


class ResxMerge(unittest.TestCase):
    def test_keys_added_on_both_sides_are_kept(self):
        base = resx(("A", "a"))
        merged = merge.merge_resx(base, resx(("A", "a"), ("B", "b")), resx(("A", "a"), ("C", "c")))
        self.assertEqual(resx(("A", "a"), ("B", "b"), ("C", "c")), merged)

    def test_a_change_on_the_other_side_is_taken(self):
        base = resx(("A", "a"), ("B", "b"))
        merged = merge.merge_resx(base, base, resx(("A", "new"), ("B", "b")))
        self.assertEqual(resx(("A", "new"), ("B", "b")), merged)

    def test_the_same_key_changed_two_ways_is_a_conflict(self):
        base = resx(("A", "a"))
        self.assertIsNone(merge.merge_resx(base, resx(("A", "x")), resx(("A", "y"))))

    def test_a_key_removed_here_and_changed_there_is_a_conflict(self):
        base = resx(("A", "a"), ("B", "b"))
        self.assertIsNone(merge.merge_resx(base, resx(("A", "a")), resx(("A", "a"), ("B", "changed"))))

    def test_the_last_entry_can_be_followed_by_root_on_the_same_line(self):
        base = resx(("A", "a")).replace("</data>\n</root>", "</data></root>")
        theirs = resx(("A", "a"), ("C", "c")).replace("</data>\n</root>", "</data></root>")
        merged = merge.merge_resx(base, base, theirs)
        self.assertIsNotNone(merged)
        self.assertIn('<data name="C"', merged)
        self.assertEqual(1, merged.count('<data name="A"'))

    def test_a_self_closing_entry_does_not_swallow_the_next_one(self):
        base = '<root>\n  <data name="E" />\n  <data name="A"><value>a</value></data>\n</root>\n'
        theirs = '<root>\n  <data name="E" />\n  <data name="A"><value>a</value></data>\n  <data name="B"><value>b</value></data>\n</root>\n'
        ours = '<root>\n  <data name="E" />\n  <data name="A"><value>changed</value></data>\n</root>\n'
        merged = merge.merge_resx(base, ours, theirs)
        self.assertEqual(
            '<root>\n  <data name="E" />\n  <data name="A"><value>changed</value></data>\n'
            '  <data name="B"><value>b</value></data>\n</root>\n',
            merged,
        )

    def test_each_entry_is_found_on_its_own(self):
        text = '<root>\n  <data name="E" />\n  <data name="A"><value>a</value></data></root>'
        self.assertEqual(["E", "A"], [m.group(1) for m in merge.DATA.finditer(text)])

    def test_windows_line_endings_are_kept(self):
        base = resx(("A", "a")).replace("\n", "\r\n")
        ours = resx(("A", "a"), ("B", "b")).replace("\n", "\r\n")
        theirs = resx(("A", "a"), ("C", "c"))
        merged = merge.merge_resx(base, ours, theirs)
        self.assertNotIn("\n", merged.replace("\r\n", ""))
        self.assertIn('<data name="C"', merged)


class WhatsNewMerge(unittest.TestCase):
    def test_both_sides_lines_are_kept_with_this_branch_first(self):
        text = (
            "items = [\n<<<<<<< this branch\n    Translated(Strings.WhatsNew.A),\n=======\n"
            "    Translated(Strings.WhatsNew.B),\n>>>>>>> other branch\n    Translated(Strings.WhatsNew.Old),\n]"
        )
        self.assertEqual(
            "items = [\n    Translated(Strings.WhatsNew.A),\n    Translated(Strings.WhatsNew.B),\n"
            "    Translated(Strings.WhatsNew.Old),\n]",
            merge.settle_whats_new(text),
        )

    def test_any_other_line_is_a_real_conflict(self):
        text = "<<<<<<< a\n    Translated(Strings.WhatsNew.A),\n=======\n    var x = 1;\n>>>>>>> b\n"
        self.assertIsNone(merge.settle_whats_new(text))

    def test_a_conflict_that_never_closes_is_left_alone(self):
        text = "<<<<<<< a\n    Translated(Strings.WhatsNew.A),\n=======\n    Translated(Strings.WhatsNew.B),"
        self.assertIsNone(merge.settle_whats_new(text))


INDEX_TEMPLATE = ROOT / "src" / "Stikling.Web" / "wwwroot" / "index.html"
ASSET_LINKS = ROOT / "src" / "Stikling.Web" / "wwwroot" / ".well-known" / "assetlinks.json"

LANGUAGES = [
    {"code": "en", "name": "English"},
    {"code": "da", "name": "Dansk"},
]

TEXT_KEYS = (
    "title description ogImageAlt languageSuggest shellOpening shellStarting shellError shellReload "
    "shellClose shellStartFailed shellUnsupported shellTryAgain helpTitle helpDescription privacyTitle "
    "privacyDescription deletionTitle deletionDescription guidesTitle guidesDescription "
    "cabinetTitle cabinetDescription"
).split()
PAGE_TEXTS = {
    code: {**{key: f"{code} {key}" for key in TEXT_KEYS}, "openButton": label}
    for code, label in (("en", "Open Stikling"), ("da", "Åbn Stikling"))
}


class PreparePreview(unittest.TestCase):
    """A preview of a pull request must not reach the real API or sign-in."""

    def site(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        return pathlib.Path(tmp.name)

    def test_the_preview_has_no_settings_and_no_offline_copy(self):
        root = self.site()
        for name in ("appsettings.Production.json", "appsettings.Development.json"):
            (root / name).write_text('{"Api": {"Address": "https://api.example.com"}}', encoding="utf-8")
            (root / f"{name}.br").write_bytes(b"old")
        (root / "service-worker.js").write_text("published", encoding="utf-8")
        preview.main(["prepare-preview.py", str(root)])
        for name in ("appsettings.Production.json", "appsettings.Development.json"):
            self.assertEqual({}, json.loads((root / name).read_text(encoding="utf-8")))
        self.assertEqual([], list(root.rglob("*.br")))
        self.assertEqual(preview.WORKER.read_bytes(), (root / "service-worker.js").read_bytes())
        self.assertIn("noindex", (root / "_headers").read_text(encoding="utf-8"))

    def test_it_stops_when_the_settings_are_missing(self):
        with self.assertRaises(SystemExit):
            preview.main(["prepare-preview.py", str(self.site())])


class PreviewComment(unittest.TestCase):
    """The comment is sent as a mail, so it has to say what to look at."""

    ADDRESS = "https://pr-7.stikling-previews.pages.dev"

    def comment(self, body):
        return comments.comment("Add a light map", body, "abc123", self.ADDRESS)

    def test_it_has_the_title_the_link_and_only_the_section_on_what_to_try(self):
        text = self.comment(
            "A new page.\r\n\r\n## What to try\r\n\r\n- Open `/light-map` and move a lamp.\r\n\r\n## How it was checked\r\n\r\nTests.")
        self.assertIn("**Add a light map**", text)
        self.assertIn(f"Open the preview: {self.ADDRESS}\n", text)
        self.assertIn(f"- Open [/light-map]({self.ADDRESS}/light-map) and move a lamp.", text)
        self.assertIn("abc123", text)
        self.assertNotIn("A new page.", text)
        self.assertNotIn("Tests.", text)

    def test_without_the_section_it_has_the_first_paragraph(self):
        for body in ("## Summary\n\nA new page.\n\nMore.", "A new page.\n\n## What to try\n\n<!-- Pages to open -->\n"):
            text = self.comment(body)
            self.assertIn("**What to try**\n\nA new page.\n", text)
            self.assertNotIn("More.", text)
            self.assertNotIn("<!--", text)

    def test_an_empty_description_gives_just_the_link(self):
        text = self.comment("")
        self.assertIn(self.ADDRESS, text)
        self.assertNotIn("What to try", text)


class PreparePages(unittest.TestCase):
    """Runs prepare-pages.py over a dummy site made from the real index.html template."""

    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.root = pathlib.Path(tmp.name) / "wwwroot"
        cls.root.mkdir()
        shutil.copyfile(INDEX_TEMPLATE, cls.root / "index.html")
        (cls.root / ".well-known").mkdir()
        shutil.copyfile(ASSET_LINKS, cls.root / ".well-known" / "assetlinks.json")
        (cls.root / "appsettings.Production.json").write_text(json.dumps({
            "Clerk": {"FrontendApi": "https://clerk.example.com"},
            "Api": {"Address": "https://api.example.com/v1/"},
        }), encoding="utf-8")
        (cls.root / "service-worker-assets.js").write_text(
            'self.serviceWorkerAssets = { "assets": [\n'
            '  { "hash": "sha256-oldindex", "url": "index.html" },\n'
            '  { "hash": "sha256-oldsitemap", "url": "sitemap.xml" }\n'
            "] };\n",
            encoding="utf-8",
        )
        rendered = pathlib.Path(tmp.name) / "rendered"
        rendered.mkdir()
        (rendered / "languages.json").write_text(json.dumps(LANGUAGES), encoding="utf-8")
        for language in LANGUAGES:
            code = language["code"]
            folder = rendered / code
            folder.mkdir(parents=True)
            (folder / "text.json").write_text(json.dumps(PAGE_TEXTS[code], ensure_ascii=False), encoding="utf-8")
            (folder / "front.html").write_text(
                '<div class="intro" id="intro"><footer><a href="guides">Guides</a></footer></div>',
                encoding="utf-8",
            )
            links = (
                '<p><a href="settings?section=calendar">Calendar</a> <a href="shelf">Shelf</a> '
                '<a href="guides">Guides</a> <a href="privacy#error-reports">Reports</a> '
                '<a href="#top">Top</a> <a href="mailto:support@stikling.app">Mail</a></p>'
            )
            for name in pages.PAGES:
                (folder / f"{name}.html").write_text(f"<h1>{name}</h1>{links}", encoding="utf-8")
            (folder / "guides.json").write_text(json.dumps([
                {
                    "id": guide_id,
                    "title": f"{code} title {guide_id}",
                    "headline": f"{code} headline {guide_id}",
                    "description": f"{code} description {guide_id}",
                    "image": {
                        "file": "img/guides/thrips-adult.webp", "width": 800, "height": 703, "alt": f"{code} photo",
                    } if guide_id == "thrips" else None,
                }
                for guide_id in GUIDE_IDS
            ], ensure_ascii=False), encoding="utf-8")
            (folder / "guides.html").write_text(
                '<a class="back-link" data-only-top="true" href="more">More</a><h1>Guides</h1>'
                + "".join(f'<a href="guides/{guide_id}">x</a>' for guide_id in GUIDE_IDS),
                encoding="utf-8",
            )
            guides_folder = folder / "guides"
            guides_folder.mkdir()
            for guide_id in GUIDE_IDS:
                (guides_folder / f"{guide_id}.html").write_text(
                    f'<a class="back-link" href="guides">Back to Guides</a><h1>{guide_id}</h1>'
                    '<p><a href="guides/thrips">Thrips</a> <a href="pests">Pests</a> '
                    '<a href="https://example.org/x">src</a></p>',
                    encoding="utf-8",
                )
        pages.main(["prepare-pages.py", str(cls.root), "/", str(rendered)])
        cls._texts = {}

    def read_text(self, path):
        text = self._texts.get(path)
        if text is None:
            text = path.read_text(encoding="utf-8")
            self._texts[path] = text
        return text

    def output(self, *parts):
        return self.read_text(self.root.joinpath(*parts))

    def test_front_pages_have_localized_titles_and_structured_data(self):
        urls = {"en": "https://stikling.app/", "da": "https://stikling.app/da/"}
        for code in ("en", "da"):
            with self.subTest(language=code):
                front = self.output(pages.prefix(code), "index.html")
                self.assertIn(f'<meta property="og:title" content="{PAGE_TEXTS[code]["title"]}"', front)
                self.assertIn('id="intro"', front)
                match = re.search(r'<script type="application/ld\+json">(.*?)</script>', front, re.S)
                self.assertIsNotNone(match)
                by_type = {entry["@type"]: entry for entry in json.loads(match.group(1))["@graph"]}
                site = by_type["WebSite"]
                self.assertEqual("https://stikling.app/", site["url"])
                self.assertEqual(["en", "da"], site["inLanguage"])
                app = by_type["WebApplication"]
                self.assertEqual(PAGE_TEXTS[code]["description"], app["description"])
                self.assertEqual(urls[code], app["url"])
                self.assertEqual(code, app["inLanguage"])
                self.assertEqual(["en", "da"], app["availableLanguage"])
                self.assertEqual(["https://github.com/LaugeM/stikling"], app["sameAs"])

    def test_reading_pages_open_the_app_and_load_stylesheets_without_scripts(self):
        for code in ("en", "da"):
            home = "." if code == "en" else "da/"
            for name in pages.PAGES:
                with self.subTest(language=code, page=name):
                    html = self.output(pages.prefix(code), f"{name}.html")
                    main = re.search(r"<main\b[^>]*>(.*?)</main>", html, re.S)
                    self.assertIsNotNone(main)
                    header = re.search(r'<header class="static-header">(.*?)</header>', main.group(1), re.S)
                    self.assertIsNotNone(header)
                    brand = re.search(r'<a class="intro-brand" href="([^"]+)">(.*?)</a>', header.group(1), re.S)
                    self.assertIsNotNone(brand)
                    self.assertEqual(home, brand.group(1))
                    self.assertIn("icon-192.png", brand.group(2))
                    self.assertIn("Stikling", brand.group(2))
                    opens = re.search(
                        r'<a class="btn btn-outline-primary" href="([^"]*#open)">(.*?)</a>', header.group(1), re.S
                    )
                    self.assertIsNotNone(opens)
                    self.assertEqual(f"{home}#open", opens.group(1))
                    self.assertEqual(PAGE_TEXTS[code]["openButton"], opens.group(2))
                    self.assertIn('class="language-links"', header.group(1))
                    if name not in pages.TOOLS:
                        self.assertNotIn("application/ld+json", html)
                    links = re.findall(r'<link\b[^>]*rel="stylesheet"[^>]*>', html)
                    for href in ("lib/bootstrap/dist/css/bootstrap.min.css", "css/app.css", "Stikling.Web.styles.css"):
                        self.assertIn(f'href="{href}"', "".join(links))
                    for link in links:
                        self.assertNotIn("media=", link)

    def test_a_tool_runs_on_its_own_page_in_each_language(self):
        for name, script in pages.TOOLS.items():
            for code in ("en", "da"):
                with self.subTest(tool=name, language=code):
                    html = self.output(pages.prefix(code), f"{name}.html")
                    self.assertEqual(1, html.count(f'<script type="module" src="{script}"></script>'))
                    data = json.loads(re.search(r'<script type="application/ld\+json">(.*?)</script>', html, re.S).group(1))
                    self.assertEqual("WebApplication", data["@type"])
                    self.assertEqual(self.page_url(code, name), data["url"])
                    self.assertEqual(code, data["inLanguage"])
            self.assertTrue((ROOT / "src" / "Stikling.Web" / "wwwroot" / script).is_file())
            self.assertNotIn(script, self.output("help.html"))
            self.assertNotIn(script, self.output("404.html"))

    def test_404_is_only_the_app_shell(self):
        html = self.output("404.html")
        self.assertNotIn('id="intro"', html)
        self.assertNotIn('class="static-page"', html)
        self.assertNotIn("application/ld+json", html)

    def test_every_page_covers_all_its_inline_scripts_including_the_importmap(self):
        outputs = [("index.html",), ("da", "index.html")]
        outputs += [(f"{name}.html",) for name in pages.PAGES]
        outputs += [("da", f"{name}.html") for name in pages.PAGES]
        outputs += [("guides", "index.html"), ("da", "guides", "index.html")]
        outputs += [("guides", f"{guide_id}.html") for guide_id in GUIDE_IDS]
        outputs += [("da", "guides", f"{guide_id}.html") for guide_id in GUIDE_IDS]
        outputs.append(("404.html",))
        for parts in outputs:
            with self.subTest(page="/".join(parts)):
                html = self.output(*parts)
                self.assertNotRegex(html, r'<link\b[^>]*(?:_framework/|id="webassembly")')
                tags = re.findall(r'<meta http-equiv="Content-Security-Policy" content="([^"]*)" />', html)
                self.assertEqual(1, len(tags))
                script_src = next(d for d in tags[0].split("; ") if d.startswith("script-src "))
                for body in pages.inline_scripts(html):
                    self.assertIn(pages.sha256(body), script_src)

    def test_service_worker_manifest_hashes_match_the_written_files(self):
        manifest = self.output("service-worker-assets.js")
        for name in ("index.html", "sitemap.xml"):
            digest = base64.b64encode(hashlib.sha256((self.root / name).read_bytes()).digest()).decode()
            pattern = r'"hash":\s*"sha256-' + re.escape(digest) + r'"\s*,\s*"url":\s*"' + re.escape(name) + r'"'
            self.assertRegex(manifest, pattern)

    @staticmethod
    def page_names():
        return ["", *pages.PAGES, pages.GUIDES, *(pages.GUIDES + guide_id for guide_id in GUIDE_IDS)]

    def page_file(self, code, name):
        file_name = name + "index.html" if name == "" or name.endswith("/") else f"{name}.html"
        return self.root / pages.prefix(code) / file_name

    def page_text(self, code, name):
        return self.read_text(self.page_file(code, name))

    def page_url(self, code, name):
        return "https://stikling.app/" + pages.prefix(code) + name

    def all_pages(self):
        for code in ("en", "da"):
            for name in self.page_names():
                yield code, name

    def test_the_sitemap_lists_every_static_page_exactly_once(self):
        locs = re.findall(r"<loc>([^<]+)</loc>", self.output("sitemap.xml"))
        self.assertEqual(54, len(locs))
        self.assertEqual(len(locs), len(set(locs)))
        for url in (
            "https://stikling.app/guides/",
            "https://stikling.app/da/guides/",
            "https://stikling.app/guides/thrips",
            "https://stikling.app/da/guides/thrips",
        ):
            self.assertIn(url, locs)

    def test_every_guide_has_a_page_in_both_languages_and_no_guides_html_is_left(self):
        guide_files = 0
        for code in ("en", "da"):
            with self.subTest(language=code):
                folder = self.root / pages.prefix(code)
                self.assertTrue((folder / "guides" / "index.html").is_file())
                self.assertFalse((folder / "guides.html").exists())
                for guide_id in GUIDE_IDS:
                    self.assertTrue((folder / "guides" / f"{guide_id}.html").is_file(), guide_id)
                guide_files += len(list((folder / "guides").glob("*.html")))
        self.assertEqual(44, guide_files)

    def test_every_page_has_its_own_canonical_and_alternates_in_both_languages(self):
        for code, name in self.all_pages():
            with self.subTest(page=f"{code}/{name}"):
                html = self.page_text(code, name)
                url = self.page_url(code, name)
                self.assertEqual(1, html.count('rel="canonical"'))
                self.assertIn(f'<link rel="canonical" href="{url}" />', html)
                self.assertEqual(3, html.count('rel="alternate"'))
                en_url = self.page_url("en", name)
                da_url = self.page_url("da", name)
                self.assertIn(f'<link rel="alternate" hreflang="en" href="{en_url}" />', html)
                self.assertIn(f'<link rel="alternate" hreflang="da" href="{da_url}" />', html)
                self.assertIn(f'<link rel="alternate" hreflang="x-default" href="{en_url}" />', html)
                self.assertIn(f'<html lang="{code}">', html)

    def test_guide_pages_and_the_list_have_their_own_titles_with_the_app_name(self):
        self.assertIn("<title>en guidesTitle · Stikling</title>", self.output("guides", "index.html"))
        self.assertIn("<title>da guidesTitle · Stikling</title>", self.output("da", "guides", "index.html"))
        thrips = self.output("da", "guides", "thrips.html")
        self.assertIn("<title>da title thrips · Stikling</title>", thrips)
        self.assertIn("<title>en title thrips · Stikling</title>", self.output("guides", "thrips.html"))

    def test_each_guide_page_has_one_article_structured_data_script(self):
        for code, name in self.all_pages():
            if not (name.startswith(pages.GUIDES) and name != pages.GUIDES):
                continue
            with self.subTest(page=f"{code}/{name}"):
                html = self.page_text(code, name)
                scripts = re.findall(r'<script type="application/ld\+json">(.*?)</script>', html, re.S)
                self.assertEqual(1, len(scripts))
                data = json.loads(scripts[0])
                guide_id = name[len(pages.GUIDES):]
                self.assertEqual("https://schema.org", data["@context"])
                self.assertEqual("Article", data["@type"])
                self.assertEqual(f"{code} headline {guide_id}", data["headline"])
                self.assertEqual(f"{code} description {guide_id}", data["description"])
                self.assertEqual(code, data["inLanguage"])
                self.assertEqual({"@type": "WebPage", "@id": self.page_url(code, name)}, data["mainEntityOfPage"])
                self.assertEqual("Stikling", data["publisher"]["name"])
                self.assertEqual("Stikling", data["author"]["name"])
                self.assertEqual("https://stikling.app/icon-192.png", data["publisher"]["logo"]["url"])
                expected_image = (
                    "https://stikling.app/img/guides/thrips-adult.webp"
                    if guide_id == "thrips"
                    else "https://stikling.app/img/preview.png"
                )
                self.assertEqual(expected_image, data["image"])
                for gone in ("HowTo", "FAQPage", "WebApplication", "WebSite"):
                    self.assertNotIn(gone, html)

    def test_link_previews_show_a_guides_own_photo_and_the_app_elsewhere(self):
        app = ["https://stikling.app/img/preview.png", "1200", "630"]
        photo = ["https://stikling.app/img/guides/thrips-adult.webp", "800", "703"]
        for code, name in self.all_pages():
            with self.subTest(page=f"{code}/{name}"):
                html = self.page_text(code, name)
                shown = [
                    re.findall(rf'<meta property="{key}" content="([^"]*)" />', html)
                    for key in ("og:image", "og:image:width", "og:image:height", "og:image:alt")
                ]
                own = name == pages.GUIDES + "thrips"
                alt = f"{code} photo" if own else PAGE_TEXTS[code]["ogImageAlt"]
                self.assertEqual([[value] for value in [*(photo if own else app), alt]], shown)

    def test_the_guides_index_has_no_structured_data(self):
        for code in ("en", "da"):
            with self.subTest(language=code):
                html = self.output(pages.prefix(code), "guides", "index.html")
                self.assertNotIn("application/ld+json", html)
                for gone in ("HowTo", "FAQPage", "WebApplication", "WebSite"):
                    self.assertNotIn(gone, html)

    def test_only_guide_pages_keep_the_back_link_to_the_list(self):
        for code, name in self.all_pages():
            with self.subTest(page=f"{code}/{name}"):
                html = self.page_text(code, name)
                if name.startswith(pages.GUIDES) and name != pages.GUIDES:
                    back = "guides/" if code == "en" else "da/guides/"
                    self.assertEqual(1, html.count('class="back-link"'))
                    self.assertIn(f'<a class="back-link" href="{back}">', html)
                elif name == pages.GUIDES or name in pages.PAGES:
                    self.assertNotIn('class="back-link"', html)

    def test_no_page_links_to_a_file_that_does_not_exist(self):
        checked = {}
        for code, name in self.all_pages():
            with self.subTest(page=f"{code}/{name}"):
                html = self.page_text(code, name)
                if name == "":
                    block = re.search(r'id="intro".*?</footer>', html, re.S)
                else:
                    block = re.search(r"<main\b[^>]*>(.*?)</main>", html, re.S)
                self.assertIsNotNone(block)
                for href in re.findall(r'<a\b[^>]*?\bhref="([^"]*)"', block.group(0)):
                    if "://" in href or href.startswith("mailto:") or href.startswith("#"):
                        continue
                    path = href.split("#", 1)[0]
                    self.assertNotIn(path, ("settings?section=calendar", "shelf", "pests"))
                    if path == ".":
                        path = ""
                    target = path + "index.html" if path == "" or path.endswith("/") else path + ".html"
                    if target not in checked:
                        checked[target] = (self.root / target).is_file()
                    self.assertTrue(checked[target], f"{code}/{name} links to {href}")
        for code in ("en", "da"):
            help_page = self.output(pages.prefix(code), "help.html")
            self.assertIn("Calendar", help_page)
            self.assertIn("Shelf", help_page)

    def test_llms_txt_is_copied_byte_for_byte_and_lists_every_guide(self):
        source = (ROOT / ".github" / "scripts" / "llms.txt").read_bytes()
        written = (self.root / "llms.txt").read_bytes()
        self.assertEqual(source, written)
        self.assertLess(len(written), 10240)
        text = written.decode("utf-8")
        self.assertIn("https://stikling.app/llms-full.txt", text)
        for guide_id in GUIDE_IDS:
            self.assertIn(f"https://stikling.app/guides/{guide_id}", text)

    def test_llms_full_txt_appends_the_help_page_as_markdown(self):
        llms = (self.root / "llms.txt").read_text(encoding="utf-8")
        full = (self.root / "llms-full.txt").read_text(encoding="utf-8")
        self.assertTrue(full.startswith(llms))
        self.assertIn("\n## Help\n\n", full)
        self.assertIn("[Guides](https://stikling.app/guides/)", full)
        self.assertIn("https://stikling.app/privacy#error-reports", full)
        self.assertNotIn("settings?section", full)
        self.assertNotIn("](https://stikling.app/shelf)", full)


class HiddenFiles(unittest.TestCase):
    """deploy.yml uploads every hidden file, so prepare-pages.py only lets the ones the site needs through."""

    def site(self, *names):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = pathlib.Path(tmp.name)
        for name in names:
            (root / name).parent.mkdir(parents=True, exist_ok=True)
            (root / name).write_text("x", encoding="utf-8")
        return root

    def test_the_app_link_file_and_nojekyll_pass(self):
        pages.check_hidden(self.site(".well-known/assetlinks.json", ".nojekyll", "index.html"))

    def test_a_missing_app_link_file_stops_the_build(self):
        with self.assertRaises(SystemExit):
            pages.check_hidden(self.site(".nojekyll", "index.html"))

    def test_any_other_hidden_file_or_folder_stops_the_build(self):
        for stray in (".env", "lib/.gitignore", ".git/config", ".well-known/.secret"):
            with self.subTest(stray=stray), self.assertRaises(SystemExit):
                pages.check_hidden(self.site(".well-known/assetlinks.json", stray))


class AssetLinks(unittest.TestCase):
    """The Android app's App Link: stikling.app vouches for the app signed with the app-signing key."""

    def test_it_names_the_app_and_one_sha256_fingerprint(self):
        statements = json.loads(ASSET_LINKS.read_text(encoding="utf-8"))
        statement = statements[0]
        self.assertEqual(1, len(statements))
        self.assertEqual(["delegate_permission/common.handle_all_urls"], statement["relation"])
        self.assertEqual("android_app", statement["target"]["namespace"])
        self.assertEqual("app.stikling", statement["target"]["package_name"])
        fingerprints = statement["target"]["sha256_cert_fingerprints"]
        self.assertEqual(1, len(fingerprints))
        self.assertRegex(fingerprints[0], r"^(?:[0-9A-F]{2}:){31}[0-9A-F]{2}$")


class IndexNowKey(unittest.TestCase):
    def test_exactly_one_key_file_whose_content_is_its_name(self):
        wwwroot = ROOT / "src" / "Stikling.Web" / "wwwroot"
        keys = [entry for entry in wwwroot.iterdir() if re.fullmatch(r"[0-9a-f]{32}\.txt", entry.name)]
        self.assertEqual(1, len(keys))
        self.assertEqual(keys[0].name[: -len(".txt")], keys[0].read_text(encoding="utf-8"))
        self.assertEqual(indexnow.KEY, keys[0].name[: -len(".txt")])


class IndexNowPages(unittest.TestCase):
    """A deploy only tells IndexNow about the pages it changed, and about any page it can't tell for."""

    OLD, NEW = "a" * 40, "b" * 40
    ONE, TWO = f"{indexnow.SITE}guides/", f"{indexnow.SITE}da/guides/"

    def page(self, sha=OLD, title="Thrips", description="Silvery leaves", body="<p>Look under the leaves.</p>", script="1", data="{}"):
        return (
            f'<html lang="en"><head><meta http-equiv="Content-Security-Policy" content="script-src {script}" />'
            f'<meta name="description" content="{description}" /><title>{title}</title>'
            f'<meta name="stikling-release" content="{sha}" /><style>p {{ margin: {script}px }}</style>'
            f'<link rel="stylesheet" href="css/app.{script}.css" /><script type="application/ld+json">{data}</script></head>'
            f'<body>{body}<script src="_framework/blazor.{script}.js"></script><script>start({script});</script></body></html>'
        )

    def run_deploy(self, before, after, note=True):
        """What is sent when the live site goes from one set of pages to another. The sitemap lists the pages there are."""
        sent, site = [], {}

        def fetch(url):
            if url == f"{indexnow.SITE}sitemap.xml":
                locs = "".join(f"<url><loc>{page}</loc></url>" for page in site if page != indexnow.SITE)
                return f'<urlset xmlns="{indexnow.NAMESPACE["s"]}">{locs}</urlset>'
            if isinstance(site[url], Exception):
                raise site[url]
            return site[url]

        with tempfile.TemporaryDirectory() as tmp, \
                mock.patch.object(indexnow, "fetch", fetch), \
                mock.patch.object(indexnow, "send", sent.extend), \
                mock.patch.object(indexnow.time, "sleep"), \
                mock.patch.dict("os.environ", GITHUB_SHA=self.NEW), \
                contextlib.redirect_stdout(io.StringIO()):
            file = str(pathlib.Path(tmp) / "before.json")
            site.update({indexnow.SITE: self.page(self.OLD), **before})
            if note:
                indexnow.main(["indexnow.py", "before", file])
            site.clear()
            site.update({indexnow.SITE: self.page(self.NEW), **after})
            indexnow.main(["indexnow.py", "after", file])
        return sent

    def test_a_deploy_that_only_changes_the_app_sends_nothing(self):
        before = {self.ONE: self.page(), self.TWO: self.page()}
        after = {url: self.page(self.NEW, script="2") for url in before}
        self.assertEqual([], self.run_deploy(before, after))

    def test_only_the_page_that_reads_differently_is_sent(self):
        before = {self.ONE: self.page(), self.TWO: self.page()}
        for change in (
            {"title": "Thrips on houseplants"},
            {"description": "Black droppings"},
            {"body": "<p>Look on top of the leaves.</p>"},
            {"body": "<h2>Look under the leaves.</h2>"},
            {"body": '<p>Look under the <a href="guides/scale">leaves</a>.</p>'},
            {"data": '{"@type": "Article"}'},
        ):
            with self.subTest(change=change):
                after = {self.ONE: self.page(self.NEW), self.TWO: self.page(self.NEW, **change)}
                self.assertEqual([self.TWO], self.run_deploy(before, after))

    def test_new_and_removed_pages_are_sent(self):
        new, gone = f"{indexnow.SITE}guides/new", f"{indexnow.SITE}guides/gone"
        before = {self.ONE: self.page(), self.TWO: self.page(), gone: self.page()}
        after = {self.ONE: self.page(self.NEW), self.TWO: self.page(self.NEW), new: self.page(self.NEW)}
        self.assertEqual([new, gone], self.run_deploy(before, after))

    def test_a_page_that_cant_be_compared_is_sent(self):
        same = {self.ONE: self.page(self.NEW), self.TWO: self.page(self.NEW)}
        for error in (OSError("no answer"), http.client.IncompleteRead(b"")):
            with self.subTest(error=error):
                self.assertEqual([self.TWO], self.run_deploy({self.ONE: self.page(), self.TWO: error}, same))
                self.assertEqual([self.TWO], self.run_deploy({self.ONE: self.page(), self.TWO: self.page()}, {**same, self.TWO: error}))
        # Still the old page from the cache when the waiting ends
        self.assertEqual([self.TWO], self.run_deploy({self.ONE: self.page(), self.TWO: self.page()}, {**same, self.TWO: self.page()}))

    def test_every_page_is_sent_without_a_note_from_before(self):
        after = {self.ONE: self.page(self.NEW), self.TWO: self.page(self.NEW)}
        self.assertEqual([self.ONE, self.TWO], self.run_deploy(after, after, note=False))


class CommitAuthors(unittest.TestCase):
    """A pull request from LaugeM may only name LaugeM and bots, or a stranger gets the credit on GitHub."""

    ME = "46719124+LaugeM@users.noreply.github.com"
    BOT = "49699333+dependabot[bot]@users.noreply.github.com"
    STRANGER = "someone@users.noreply.github.com"

    def test_lauge_and_bots_pass(self):
        self.assertEqual([], authors.problems(self.ME, self.ME, "Add a thing"))
        self.assertEqual([], authors.problems("LaugeM@users.noreply.github.com", self.ME, "Add a thing"))
        self.assertEqual([], authors.problems(self.BOT, "noreply@github.com", "Bump a package"))

    def test_someone_else_fails(self):
        self.assertEqual(["author"], authors.problems(self.STRANGER, self.ME, "Add a thing"))
        self.assertEqual(["committer"], authors.problems(self.ME, self.STRANGER, "Add a thing"))
        self.assertEqual(["author"], authors.problems("agent@example.invalid", self.ME, "Add a thing"))
        self.assertEqual(["author", "committer"], authors.problems("", "", "Add a thing"))

    def test_github_only_commits(self):
        self.assertEqual(["author"], authors.problems("noreply@github.com", "noreply@github.com", "Add a thing"))

    def test_addresses_that_only_look_right(self):
        for address in ("1+LaugeM@users.noreply.github.com", "dependabot[bot]@users.noreply.github.com.example.com",
                        "x" + self.ME, "1+someone@users.noreply.github.com"):
            self.assertEqual(["author"], authors.problems(address, self.ME, "Add a thing"), address)

    def test_co_authors(self):
        message = "Add a thing\n\nco-authored-by: Someone <{}>\n"
        self.assertEqual([], authors.problems(self.ME, self.ME, message.format(self.ME)))
        self.assertEqual(["co-author"], authors.problems(self.ME, self.ME, message.format(self.STRANGER)))
        self.assertEqual(["co-author"], authors.problems(self.ME, self.ME, "Add a thing\n\nCo-Authored-By: Someone"))

    def test_a_branch(self):
        with tempfile.TemporaryDirectory() as folder:
            def git(*args):
                return subprocess.run(["git", "-C", folder, *args], check=True, capture_output=True, text=True).stdout.strip()

            def commit(name, address):
                git("-c", f"user.name={name}", "-c", f"user.email={address}", "commit", "--allow-empty", "-m", "Add a thing")
                return git("rev-parse", "HEAD")

            def check(base, head):
                return subprocess.run([sys.executable, ROOT / ".github/scripts/check-commit-authors.py", base, head],
                                      cwd=folder, capture_output=True, text=True)

            git("init", "--quiet")
            git("config", "commit.gpgsign", "false")
            old = commit("A Stranger", self.STRANGER)  # already on main, so not this branch's problem
            good = commit("LaugeM", self.ME)
            bad = commit("A Stranger", self.STRANGER)
            self.assertEqual(0, check(old, good).returncode)
            result = check(old, bad)
            self.assertEqual(1, result.returncode)
            self.assertIn(bad[:8], result.stdout)
            self.assertNotIn(good[:8], result.stdout)
            self.assertNotIn("Stranger", result.stdout)
            self.assertNotIn(self.STRANGER, result.stdout)
            self.assertEqual(1, check(bad, bad).returncode)


class PhoneTabs(unittest.TestCase):
    APP = {"id": "1", "url": "https://stikling.app/plants"}
    OLD = {"id": "2", "url": "https://stikling.app/"}
    NEWS = {"id": "3", "url": "https://example.org/"}

    @staticmethod
    def answers(slow=(), **seen):
        return lambda tab, timeout: "frozen" if tab["id"] in slow and timeout < 10 else seen.get("t" + tab["id"], "hidden")

    def test_the_visible_tab_is_found_and_the_others_are_left_over(self):
        found, others = phone.sort_tabs([self.OLD, self.NEWS, {"url": ""}, self.APP], self.answers(t1="visible", t2="frozen"))
        self.assertEqual(self.APP, found)
        self.assertEqual([(self.OLD, "frozen"), (self.NEWS, "hidden")], others)

    def test_a_tab_that_is_slow_to_answer_is_asked_again(self):
        found, others = phone.sort_tabs([self.APP], self.answers(slow="1", t1="visible"))
        self.assertEqual(self.APP, found)
        self.assertEqual([], others)

    def test_no_tab_is_found_when_none_is_visible(self):
        self.assertIsNone(phone.sort_tabs([self.APP, self.NEWS], self.answers(t3="visible"))[0])


class PhoneSerial(unittest.TestCase):
    DEVICES = "List of devices attached\n192.168.1.5:5555\tdevice\nABC123\tdevice\nXYZ\tunauthorized\n\n"

    def test_usb_comes_before_wifi(self):
        self.assertEqual("ABC123", phone.pick_serial(self.DEVICES))

    def test_wifi_when_it_is_the_only_one(self):
        self.assertEqual("192.168.1.5:5555", phone.pick_serial("List of devices attached\n192.168.1.5:5555\tdevice\n"))

    def test_a_phone_that_is_not_ready_is_skipped(self):
        self.assertIsNone(phone.pick_serial("List of devices attached\nXYZ\tunauthorized\n"))

    def test_a_named_serial_must_be_connected(self):
        self.assertEqual("ABC123", phone.pick_serial(self.DEVICES, "ABC123"))
        self.assertIsNone(phone.pick_serial(self.DEVICES, "XYZ"))


class CompareApks(unittest.TestCase):
    FILES = [("classes.dex", b"code" * 50), ("res/a.xml", b"text" * 50)]

    def compare(self, second, **options):
        with tempfile.TemporaryDirectory() as folder:
            paths = [pathlib.Path(folder) / name for name in ("a.apk", "b.apk")]
            for path, files, extra in ((paths[0], self.FILES, {}), (paths[1], second, options)):
                with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
                    for name, data in files:
                        archive.writestr(zipfile.ZipInfo(name, extra.get("date", (1981, 1, 1, 1, 1, 2))), data,
                                         zipfile.ZIP_DEFLATED, extra.get("level", 9))
            return apks.differences(*paths)

    def test_the_same_bytes_have_no_differences(self):
        self.assertEqual([], self.compare(self.FILES))

    def test_other_contents_are_named(self):
        self.assertEqual(["other contents: res/a.xml (200 and 5 bytes)"], self.compare([self.FILES[0], ("res/a.xml", b"other")]))

    def test_a_missing_and_an_extra_file_are_named(self):
        self.assertEqual(["only in the first: res/a.xml", "only in the second: res/b.xml"],
                         self.compare([self.FILES[0], ("res/b.xml", b"text" * 50)]))

    def test_another_order_is_a_difference(self):
        self.assertIn("the files come in another order", self.compare(self.FILES[::-1]))

    def test_another_time_or_compression_is_a_difference(self):
        self.assertIn("same contents, other date_time: classes.dex", self.compare(self.FILES, date=(2026, 1, 1, 0, 0, 0)))
        self.assertTrue(self.compare(self.FILES, level=0))


if __name__ == "__main__":
    unittest.main()
