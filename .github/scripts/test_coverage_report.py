"""Unit tests for .github/scripts/coverage_report.py."""
from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import coverage_report as cr


SAMPLE_JACOCO_XML = """<?xml version="1.0" encoding="UTF-8"?>
<report name="simpleJconfig-aggregate">
  <package name="me/mywiki/configurator">
    <sourcefile name="Configurator.java">
      <line nr="10" mi="0" ci="3" mb="0" cb="0"/>
      <line nr="11" mi="0" ci="2" mb="1" cb="1"/>
      <line nr="12" mi="4" ci="0" mb="0" cb="0"/>
    </sourcefile>
  </package>
</report>
"""


class CoverageReportTest(unittest.TestCase):
    def test_parse_jacoco_and_diff_coverage(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            src = root / "simpleJconfig-minimal/src/main/java/me/mywiki/configurator/Configurator.java"
            src.parent.mkdir(parents=True)
            src.write_text("// stub\n", encoding="utf-8")

            xml_path = root / "jacoco.xml"
            xml_path.write_text(SAMPLE_JACOCO_XML, encoding="utf-8")

            overall = cr.parse_jacoco_xml(xml_path, root)
            self.assertEqual(overall.covered_lines, 2)
            self.assertEqual(overall.missed_lines, 1)
            self.assertAlmostEqual(overall.line_percent, 200.0 / 3.0)
            self.assertEqual(overall.covered_branches, 1)
            self.assertEqual(overall.missed_branches, 1)

            diff_text = (
                "diff --git a/simpleJconfig-minimal/src/main/java/me/mywiki/configurator/Configurator.java "
                "b/simpleJconfig-minimal/src/main/java/me/mywiki/configurator/Configurator.java\n"
                "--- a/simpleJconfig-minimal/src/main/java/me/mywiki/configurator/Configurator.java\n"
                "+++ b/simpleJconfig-minimal/src/main/java/me/mywiki/configurator/Configurator.java\n"
                "@@ -10,0 +10,3 @@\n"
                "+line10\n"
                "+line11\n"
                "+line12\n"
            )
            changed = cr.parse_git_diff_added_lines(diff_text)
            diff = cr.compute_diff_coverage(overall, changed)
            self.assertEqual(diff.covered, 2)
            self.assertEqual(diff.uncovered, 1)
            self.assertEqual(diff.files[0].uncovered_lines, (12,))

            block = cr.render_pr_block(overall, diff, "https://example.invalid/run/1")
            self.assertIn("2 of 3 measured changed lines; 1 uncovered", block)
            self.assertIn("66.7%", block)

    def test_upsert_replaces_existing_block_and_preserves_prose(self) -> None:
        block1 = f"{cr.BEGIN}\nold\n{cr.END}"
        block2 = f"{cr.BEGIN}\nnew\n{cr.END}"
        body = f"Author intro.\n\n{block1}\n\nAuthor footer."
        self.assertEqual(cr.upsert_block(body, block2), f"Author intro.\n\n{block2}\n\nAuthor footer.")
        self.assertEqual(cr.upsert_block("Hello", block2), f"Hello\n\n{block2}")

    def test_render_badge_svg(self) -> None:
        svg = cr.render_badge_svg(88.4)
        self.assertIn("coverage: 88.4%", svg)
        self.assertIn("#97ca00", svg)
        self.assertEqual(cr.badge_color(95.0), "#4c1")
        self.assertEqual(cr.badge_color(42.0), "#e05d44")


if __name__ == "__main__":
    unittest.main()
