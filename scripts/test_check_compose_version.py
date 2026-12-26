"""Tests of check_compose_version.py."""

import tempfile
import unittest
from pathlib import Path

import check_compose_version as check


class ComposeVersionTest(unittest.TestCase):
    def problems(self, template: str, readme: str, guide: str) -> list[str]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "docs").mkdir()
            (root / "compose.module-template.yaml").write_text(f"# note\nsettings:\n  compose:\n    enabled: true\n    version: {template}\n")
            (root / "README.md").write_text(readme)
            (root / "docs/compose-viewer.md").write_text(guide)
            return check.problems(root)

    def test_pages_that_name_the_version_pass(self):
        page = "Built on Compose Multiplatform 1.13.0. An app gets 1.13.0 in its build.\nKtor 3.6.3\n"
        self.assertEqual([], self.problems("1.13.0", page, page))

    def test_an_old_version_fails_with_its_line(self):
        old = "First line\nBuilt on Compose Multiplatform 1.13.0-alpha02. An app gets 1.13.0-alpha02.\n"
        found = self.problems("1.13.0", old, "Compose Multiplatform 1.13.0")
        self.assertEqual(2, len(found))
        self.assertTrue(found[0].startswith("README.md:2 names Compose 1.13.0-alpha02"), found[0])

    def test_a_page_without_a_version_fails(self):
        found = self.problems("1.14.0-beta01", "Compose Multiplatform 1.14.0-beta01.", "Nothing here")
        self.assertEqual(1, len(found))
        self.assertIn("docs/compose-viewer.md", found[0])

    def test_a_template_without_a_version_fails(self):
        with self.assertRaises(ValueError):
            check.template_version("settings:\n  compose:\n    enabled: true\n")


if __name__ == "__main__":
    unittest.main()
