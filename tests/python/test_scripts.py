"""Tests for the Python scripts in the repository. Run from the repository root with: python -m unittest"""
import importlib.util
import pathlib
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


if __name__ == "__main__":
    unittest.main()
