import unittest

import check_playback_baseline as baseline


def profile(version_code="74332", model_host="api5-normal-sinfonlinea.fqnovel.com"):
    return {
        "schema": 1,
        "revision": 1,
        "updatedAt": "2026-11-23",
        "v5": {
            "magic": "2d4b4fca49750d433fb5ae2c226dcc56",
            "license": "646637794",
            "signKey": "b23c2a470a20d105dc3f8c4438f8272ed46d6c89ffdcdedd5108698d26e9489d",
            "deviceProfile": {
                "fields": [
                    {"key": "version_code", "value": version_code, "when": "always"},
                    {"key": "version_name", "value": "7.4.3.32", "when": "always"},
                ]
            },
            "gates": {
                "tab": {
                    "path": "/reading/bookapi/video_tab/multi_video_model/v1/",
                    "hosts": ["api5-normal-sinfonlineb.fqnovel.com"],
                    "userAgent": "tab-ua",
                },
                "model": {
                    "path": "/novel/player/multi_video_model/player/v1",
                    "host": model_host,
                    "userAgent": "model-ua",
                },
            },
        },
    }


class PlaybackBaselineTest(unittest.TestCase):
    def test_extract_keeps_only_routing_fields(self):
        extracted = baseline.extract(profile())
        self.assertEqual("74332", extracted["versionCode"])
        self.assertEqual("api5-normal-sinfonlinea.fqnovel.com", extracted["modelHost"])
        self.assertEqual(["api5-normal-sinfonlineb.fqnovel.com"], extracted["tabHosts"])
        self.assertNotIn("note", extracted)

    def test_compare_is_empty_when_everything_matches(self):
        extracted = baseline.extract(profile())
        self.assertEqual({}, baseline.compare(extracted, extracted))

    def test_compare_reports_changed_version_and_host(self):
        local = baseline.extract(profile())
        remote = baseline.extract(profile(version_code="74732", model_host="api5-normal-lf.fqnovel.com"))
        changes = baseline.compare(local, remote)
        self.assertEqual(("74332", "74732"), changes["versionCode"])
        self.assertEqual(
            ("api5-normal-sinfonlinea.fqnovel.com", "api5-normal-lf.fqnovel.com"),
            changes["modelHost"],
        )
        self.assertNotIn("license", changes)

    def test_report_mentions_each_changed_field(self):
        local = baseline.extract(profile())
        remote = baseline.extract(profile(version_code="74732"))
        report = baseline.format_report(baseline.compare(local, remote), {"revision": 2})
        self.assertIn("versionCode", report)
        self.assertIn("74732", report)
        self.assertIn("revision=2", report)


if __name__ == "__main__":
    unittest.main()
