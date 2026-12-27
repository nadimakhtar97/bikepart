import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from check_room_schema import check, PolicyError, first_production_release, require_pre_release_barrier, PRODUCTION_ASSETS

SCHEMA = Path("app/schemas/com.nadim.bikepart.shop.ShopDatabase")
POLICY = Path("app/schemas/room-policy.json")
SOURCE = Path("app/src/main/java/com/nadim/bikepart/shop")
RELEASE = {"tag": "v1.0", "commit": "a"*40, "githubReleaseId": 42, "schemaSha256": "b"*64}


class RoomPolicyTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.write(POLICY, {"mode": "pre-release", "firstRelease": None})
        self.schema(1)
        self.code(1)
        self.release = dict(RELEASE, schemaSha256=hashlib.sha256((self.root / SCHEMA / "1.json").read_bytes()).hexdigest())

    def write(self, path, value):
        p = self.root / path
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(value) if isinstance(value, dict) else value)

    def schema(self, version, marker="schema"):
        self.write(SCHEMA / f"{version}.json", {"database": {"version":version, "identityHash":marker}})

    def code(self, version, extra=""):
        self.write(SOURCE / "ShopDatabase.kt",
            f"internal const val SHOP_SCHEMA_VERSION = {version}\n@Database(version = SHOP_SCHEMA_VERSION)\n")
        self.write(SOURCE / "Shop.kt", extra)

    def released(self):
        self.write(POLICY, {"mode": "released", "firstRelease": self.release})

    def test_pre_release_allows_revising_v1(self):
        self.schema(1, "edited")
        check(self.root)

    def test_pre_release_rejects_version_bump_and_extra_exports(self):
        self.schema(2)
        self.code(2)
        with self.assertRaises(PolicyError):
            check(self.root)
        self.code(1)
        with self.assertRaises(PolicyError):
            check(self.root)

    def test_pre_release_rejects_migration_registration_and_object(self):
        for code in [".addMigrations(MIGRATION)", "val MIGRATION = object : Migration(1, 2) {}",
                     "import androidx.room.migration.Migration", "@AutoMigration(from=1,to=2)"]:
            with self.subTest(code=code):
                self.code(1, code)
                with self.assertRaises(PolicyError):
                    check(self.root)
        self.code(1, "// unrelated Migration(3, 4) example\nval prose = \".addMigrations(foo)\"")
        check(self.root)

    def test_downgrade_fallback_is_never_allowed(self):
        self.code(1, ".fallbackToDestructiveMigrationOnDowngrade()")
        with self.assertRaises(PolicyError):
            check(self.root)

    def test_export_version_must_match_file(self):
        self.write(SCHEMA / "1.json", {"database": {"version": 28}})
        with self.assertRaises(PolicyError):
            check(self.root)

    def test_first_release_requires_verified_record_and_no_schema_change(self):
        self.released()
        with self.assertRaises(PolicyError):
            check(self.root)
        check(self.root, base_policy={"mode":"pre-release","firstRelease":None},
              verify_release=lambda record, schema: None)

    def test_release_record_cannot_be_cleared_or_replaced(self):
        base = {"mode": "released", "firstRelease": self.release}
        with self.assertRaises(PolicyError):
            check(self.root, base_policy=base)
        self.released()
        self.write(POLICY, {"mode":"released", "firstRelease":dict(self.release, githubReleaseId=44)})
        with self.assertRaises(PolicyError):
            check(self.root, base_policy=base)

    def test_published_production_record_blocks_pre_release_edits(self):
        candidate = {"id": 42, "tag_name":"v1.0", "draft":False, "prerelease":False,
                     "published_at":"2026-12-27T12:00:00Z", "assets":[{"name":name} for name in PRODUCTION_ASSETS]}
        noise = [dict(candidate, id=2, draft=True), dict(candidate, id=3, prerelease=True),
                 dict(candidate, id=4, tag_name="pr-test-123"), dict(candidate, id=5, assets=[])]
        current = {"mode":"pre-release","firstRelease":None}
        require_pre_release_barrier(current, noise)
        with self.assertRaises(PolicyError):
            require_pre_release_barrier(current, noise + [candidate])
        self.assertEqual(candidate, first_production_release(noise + [dict(candidate, id=43, published_at="2026-12-28T00:00:00Z"), candidate]))
        require_pre_release_barrier({"mode":"released","firstRelease":self.release}, [candidate])

    def test_after_release_existing_exports_are_immutable(self):
        self.released()
        base = {"mode":"released","firstRelease": self.release}
        before = {(SCHEMA / "1.json").as_posix(): (self.root / SCHEMA / "1.json").read_bytes()}
        check(self.root, base_policy=base, base_exports=before)
        self.schema(1, "edited")
        with self.assertRaises(PolicyError):
            check(self.root, base_policy=base, base_exports=before)

    def test_after_release_requires_registered_adjacent_migration(self):
        self.released()
        base = {"mode":"released","firstRelease": self.release}
        before = {(SCHEMA / "1.json").as_posix(): (self.root / SCHEMA / "1.json").read_bytes()}
        self.schema(2)
        self.code(2)
        with self.assertRaises(PolicyError):
            check(self.root, base_policy=base, base_exports=before)
        self.code(2, "val MIGRATION_1_2 = object : Migration(1, 2) {}")
        with self.assertRaises(PolicyError):
            check(self.root, base_policy=base, base_exports=before)
        self.code(2, "val MIGRATION_1_2 = object : Migration(1, 2) {}\n.addMigrations(MIGRATION_1_2)")
        check(self.root, base_policy=base, base_exports=before)


if __name__ == "__main__":
    unittest.main()
