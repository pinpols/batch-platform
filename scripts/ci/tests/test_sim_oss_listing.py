# 用途：验证 SIM OSS（AWS CLI list-objects-v2）列表记录与空文件计数。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_sim_oss_listing.py。
import json
import unittest

from scripts.sim.oss_listing import summarize_listing


class OssListingTest(unittest.TestCase):
    def test_counts_files_and_detects_zero_byte_export(self):
        listing = json.dumps(
            {
                "Contents": [
                    {"Key": "outbound/", "Size": 0},
                    {"Key": "outbound/report.csv", "Size": 128},
                    {"Key": "outbound/empty.csv", "Size": 0},
                ]
            }
        )

        self.assertEqual((2, 1), summarize_listing(listing))

    def test_ignores_keep_markers_folders_and_empty_responses(self):
        for listing in (
            "",
            "{}",
            json.dumps(
                {
                    "Contents": [
                        {"Key": "outbound/", "Size": 0},
                        {"Key": "outbound/.keep", "Size": 0},
                    ]
                }
            ),
        ):
            with self.subTest(listing=listing):
                self.assertEqual((0, 0), summarize_listing(listing))

    def test_rejects_malformed_json_and_invalid_file_size(self):
        for listing in (
            "not json",
            "[]",
            json.dumps({"Contents": "bad"}),
            json.dumps({"Contents": [{"Key": "outbound/report.csv", "Size": -1}]}),
            json.dumps({"Contents": [{"Key": "outbound/report.csv", "Size": "1"}]}),
            json.dumps({"Contents": [{"Key": "", "Size": 1}]}),
        ):
            with self.subTest(listing=listing), self.assertRaises(ValueError):
                summarize_listing(listing)


if __name__ == "__main__":
    unittest.main()
