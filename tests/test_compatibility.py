from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import compatibility as compat
from collector import refresh_compatibility
from storage import Store, encode


FORMAT = {"assetFormatType": {"code": "unreal-engine"}}


class CompatibilityTests(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.db = Store(Path(directory.name) / "monitor.sqlite", create=True)
        self.addCleanup(self.db.db.close)
        with self.db.db:
            for uid in ("unsupported", "supported", "unknown", "delisted"):
                self.db.db.execute("INSERT INTO products VALUES (?,?)", (uid, encode({"title": uid})))
            self.db.set_meta("active_product_ids", ["unsupported", "supported", "unknown"])
            self.db.set_meta("engine_release", {"highest": [5, 9, 0]})
            self.db.set_meta("engine_preview", {"highest": [6, 0, 1]})
            self.db.set_source("unsupported", "compatibility", {"versions": ["5.8"]})
            self.db.set_source("supported", "compatibility", {"versions": ["5.9"]})
            self.db.set_source("delisted", "compatibility", {"versions": ["5.8"]})

    def test_parse_multiple_uploads_and_malformed_data(self):
        self.assertEqual(compat.declared_versions({**FORMAT, "versions": [
            {"engineVersions": ["UE_5.10", "UE_5.8.1"]}, {"engineVersions": ["UE_5.8", "UE_4.27"]},
        ]}), ["4.27", "5.8", "5.10"])
        with self.assertRaises(ValueError):
            compat.declared_versions({**FORMAT, "versions": [{"engineVersions": ["UE_5.8"]}, {"engineVersions": []}]})

    def test_version_labels_use_ranges_without_bridging_gaps(self):
        versions = [f"5.{n}" for n in range(1, 10)] + [f"4.{n}" for n in range(2, 8)]
        self.assertEqual(compat.version_label({"versions": versions}), "4.2 ... 4.7, 5.1 ... 5.9")
        self.assertEqual(compat.version_ranges(["5.10", "5.3", "4.27", "5.0", "5.9", "5.3"]),
                         "4.27, 5.0, 5.3, 5.9 ... 5.10")
        self.assertEqual(compat.version_label({"status": "declared", "versions": []}), "No shared version")

    def test_checked_product_leaves_reminder_and_unknown_is_not_missing(self):
        version = compat.release(self.db)
        self.assertEqual([row[0] for row in compat.missing(self.db, version)], ["unsupported"])
        url = "https://www.fab.com/i/listings/fixture"
        with patch("sources.fetch", return_value={**FORMAT, "versions": [{"engineVersions": ["UE_5.9"]}]}) as fetch:
            refresh_compatibility(self.db, "unsupported", url, {"assetFormats": [FORMAT]}, [])
            fetch.assert_called_once_with(url + "/asset-formats/unreal-engine")
        self.assertEqual(compat.missing(self.db, version), [])
        refresh_compatibility(self.db, "unsupported", url, None, [])
        self.assertEqual(compat.missing(self.db, version), [])

    def test_mutes_restore_and_repeat_scope(self):
        compat.set_product_mute(self.db, "unsupported", "5.9")
        self.assertEqual(compat.missing(self.db, "5.9"), [])
        self.assertEqual(len(compat.missing(self.db, "5.10")), 2)
        compat.set_product_mute(self.db, "unsupported", "all")
        self.assertEqual(len(compat.missing(self.db, "5.10")), 1)
        compat.set_product_mute(self.db, "unsupported")
        with self.db.db:
            self.db.set_meta(compat.HIDDEN_RELEASE, "5.9")
        self.assertFalse(compat.missing(self.db, "5.9"))
        self.assertEqual(len(compat.missing(self.db, "5.10")), 2)
        compat.remember(self.db, "5.9", 1000)
        self.assertFalse(compat.due(self.db, "5.9", {}, 1000 + 86400 - 1))
        self.assertTrue(compat.due(self.db, "5.9", {}, 1000 + 86400))
        self.assertTrue(compat.due(self.db, "5.10", {}, 1001))
        self.assertFalse(compat.due(self.db, "5.10", {compat.ENABLED: False}, 1001))

    def test_bundle_uses_common_versions_and_requires_known_members(self):
        ids = ["unsupported", "supported", "unknown"]
        self.assertEqual(compat.bundle_snapshot(self.db, ids[:2], ids),
                         {"status": "declared", "versions": []})
        self.assertEqual(compat.bundle_snapshot(self.db, ids, ids), compat.UNKNOWN)
        with self.db.db:
            self.db.set_source("unknown", "compatibility", compat.NOT_UNREAL)
            self.db.set_source("supported", "compatibility", {"versions": ["5.8", "5.9"]})
        self.assertEqual(compat.bundle_snapshot(self.db, ids, ids),
                         {"status": "declared", "versions": ["5.8"]})
