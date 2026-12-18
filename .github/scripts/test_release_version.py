import unittest

from release_version import next_version


def apk(name, code):
    return f"package: name='com.howmuch.app' versionCode='{code}' versionName='{name}'"


class VersionTest(unittest.TestCase):
    def test_upgrade_from_120(self):
        self.assertEqual(next_version(("2.0.1", 7), "v1.2.0", apk("1.2.0", 4)), ("2.0.1", 7))

    def test_same_or_stale_configuration(self):
        for old, code, expected in [("2.0.1", 7, "2.0.2"), ("2.0.9", 15, "2.0.10"),
                                    ("2.10.0", 41, "2.10.1")]:
            with self.subTest(old=old):
                self.assertEqual(next_version(("2.0.1", 7), "v" + old, apk(old, code)), (expected, code + 1))

    def test_new_major_still_needs_a_higher_code(self):
        self.assertEqual(next_version(("3.0.0", 7), "v2.0.5", apk("2.0.5", 11)), ("3.0.0", 12))

    def test_reject_bad_input(self):
        good = apk("2.0.1", 7)
        for info in ["", good.replace(".app'", ".app.beta'"), good + "\napplication-debuggable",
                     apk("2.0.2", 8), apk("2.0.1", 2_100_000_000)]:
            with self.subTest(info=info), self.assertRaises(ValueError):
                next_version(("2.0.1", 7), "v2.0.1", info)
