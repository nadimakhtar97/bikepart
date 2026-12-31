import tempfile
import unittest
from pathlib import Path

from check_core_docs import check


class CoreDocsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        (self.root / "docs/agents/flows").mkdir(parents=True)
        (self.root / "AGENTS.md").write_text("# Start here!\n# Start here!")
        (self.root / "GLOSSARY.md").touch()
        (self.root / "docs/ui-guidelines.md").touch()
        self.flow = self.root / "docs/agents/flows/shop.md"

    def test_local_and_cross_document_links(self):
        self.flow.write_text("## Shop\n[local](#shop) [root](../../../AGENTS.md#start-here-1) "
                             "[folder](../) [guide](../../ui-guidelines.md)")
        self.assertEqual(check(self.root), [])

    def test_errors_include_source_line_and_target(self):
        self.flow.write_text("[removed](ShopMigrations.kt)\n[old](../../../AGENTS.md#old)")
        self.assertEqual(check(self.root), [
            "docs/agents/flows/shop.md:1: missing or outside repository: ShopMigrations.kt",
            "docs/agents/flows/shop.md:2: missing heading: ../../../AGENTS.md#old",
        ])

    def test_ignores_examples_external_links_and_unrelated_docs(self):
        (self.root / "docs/other.md").write_text("[bad](missing)")
        self.flow.write_text("[web](https://example.org) `[example](missing)`\n"
                             "```md\n[example](missing)\n```")
        self.assertEqual(check(self.root), [])
