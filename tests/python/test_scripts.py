"""Tests for the Python scripts in the repository. Run from the repository root with: python -m unittest"""
import base64
import hashlib
import importlib.util
import json
import pathlib
import re
import shutil
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, ROOT / path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


pages = load("prepare_pages", ".github/scripts/prepare-pages.py")
merge = load("merge_keep_both", "tools/git/merge-keep-both.py")


def markdown(html):
    parser = pages.Markdown()
    parser.feed(html)
    return parser.text()


class HelpAsMarkdown(unittest.TestCase):
    def test_a_question_is_bold_over_its_answer(self):
        text = markdown("<h2>Watering</h2><details><summary>How often?</summary><p>When it is dry.</p></details>")
        self.assertEqual("### Watering\n\n**How often?**\n\nWhen it is dry.\n", text)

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
        self.assertEqual("https://o1.ingest.sentry.io", pages.origin("https://key@o1.ingest.sentry.io/2"))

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

    def test_links_stay_in_the_language_of_the_page(self):
        text = '<a href="help#a">h</a><a href="privacy">p</a><a href=".">f</a><a href="settings">s</a>'
        self.assertEqual(
            '<a href="da/help#a">h</a><a href="da/privacy">p</a><a href="da/">f</a><a href="settings">s</a>',
            pages.keep_in_language(text, "da"),
        )
        self.assertEqual(text, pages.keep_in_language(text, "en"))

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

LANGUAGES = [
    {"code": "en", "name": "English"},
    {"code": "da", "name": "Dansk"},
]

TEXT_KEYS = (
    "title description ogImageAlt languageSuggest shellOpening shellStarting shellError shellReload "
    "shellClose shellStartFailed shellUnsupported shellTryAgain helpTitle helpDescription privacyTitle "
    "privacyDescription deletionTitle deletionDescription"
).split()
PAGE_TEXTS = {
    code: {**{key: f"{code} {key}" for key in TEXT_KEYS}, "openButton": label}
    for code, label in (("en", "Open Stikling"), ("da", "Åbn Stikling"))
}


class PreparePages(unittest.TestCase):
    """Runs prepare-pages.py over a dummy site made from the real index.html template."""

    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.root = pathlib.Path(tmp.name) / "wwwroot"
        cls.root.mkdir()
        shutil.copyfile(INDEX_TEMPLATE, cls.root / "index.html")
        (cls.root / "appsettings.Production.json").write_text(json.dumps({
            "Clerk": {"FrontendApi": "https://clerk.example.com"},
            "Api": {"Address": "https://api.example.com/v1/"},
            "Sentry": {"Dsn": "https://key@o1.ingest.sentry.io/2"},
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
            (folder / "front.html").write_text('<div class="intro" id="intro"><footer></footer></div>', encoding="utf-8")
            for name in pages.PAGES:
                (folder / f"{name}.html").write_text(f"<h1>{name}</h1>", encoding="utf-8")
        pages.main(["prepare-pages.py", str(cls.root), "/", str(rendered)])

    def output(self, *parts):
        return self.root.joinpath(*parts).read_text(encoding="utf-8")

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
                    self.assertNotIn("application/ld+json", html)
                    links = re.findall(r'<link\b[^>]*rel="stylesheet"[^>]*>', html)
                    for href in ("lib/bootstrap/dist/css/bootstrap.min.css", "css/app.css", "Stikling.Web.styles.css"):
                        self.assertIn(f'href="{href}"', "".join(links))
                    for link in links:
                        self.assertNotIn("media=", link)

    def test_404_is_only_the_app_shell(self):
        html = self.output("404.html")
        self.assertNotIn('id="intro"', html)
        self.assertNotIn('class="static-page"', html)
        self.assertNotIn("application/ld+json", html)

    def test_every_page_covers_all_its_inline_scripts_including_the_importmap(self):
        outputs = [("index.html",), ("da", "index.html")]
        outputs += [(f"{name}.html",) for name in pages.PAGES]
        outputs += [("da", f"{name}.html") for name in pages.PAGES]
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


if __name__ == "__main__":
    unittest.main()
