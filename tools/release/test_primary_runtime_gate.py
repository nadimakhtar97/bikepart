"""Production publication must never use a disabled primary checkout build."""
import pathlib
import subprocess
import sys
import tempfile
import unittest

CHECK = pathlib.Path(__file__).with_name("check_primary_runtime.py")
IDENTITY = """public static final boolean DEBUG = false;
public static final String APPLICATION_ID = "com.nadim.bikepart";
public static final String BUILD_TYPE = "release";
public static final boolean CONNECTED_STAGING = false;
"""


class PrimaryRuntimePublicationGate(unittest.TestCase):
    def check_config(self, source):
        with tempfile.TemporaryDirectory() as directory:
            config = pathlib.Path(directory) / "BuildConfig.java"
            if source is not None:
                config.write_text(IDENTITY + source)
            return subprocess.run([sys.executable, str(CHECK), str(config)],
                                  capture_output=True, text=True)

    def test_disabled_runtime_blocks_publication(self):
        result = self.check_config("public static final boolean PRIMARY_CHECKOUT_RUNTIME = false;\n")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Production publication blocked", result.stderr)

    def test_only_explicit_enabled_runtime_passes(self):
        result = self.check_config("public static final boolean PRIMARY_CHECKOUT_RUNTIME = true;\n")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_wrong_variant_cannot_pass(self):
        for identity in (
            IDENTITY.replace('"release"', '"debug"'),
            IDENTITY.replace('"com.nadim.bikepart"', '"com.nadim.bikepart.staging"'),
            IDENTITY.replace("DEBUG = false", "DEBUG = true"),
            IDENTITY.replace("CONNECTED_STAGING = false", "CONNECTED_STAGING = true"),
        ):
            with self.subTest(identity=identity):
                with tempfile.TemporaryDirectory() as directory:
                    config = pathlib.Path(directory) / "BuildConfig.java"
                    config.write_text(identity + "public static final boolean PRIMARY_CHECKOUT_RUNTIME = true;")
                    result = subprocess.run([sys.executable, str(CHECK), str(config)],
                                            capture_output=True, text=True)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn("Production publication blocked", result.stderr)

    def test_missing_or_ambiguous_config_fails_closed(self):
        for source in (None, "", "public static final boolean UNRELATED = true;\n",
                       "public static final boolean PRIMARY_CHECKOUT_RUNTIME = true;\n"
                       "public static final boolean PRIMARY_CHECKOUT_RUNTIME = false;\n",
                       "// public static final boolean PRIMARY_CHECKOUT_RUNTIME = true;\n"):
            with self.subTest(source=source):
                result = self.check_config(source)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Production publication blocked", result.stderr)
