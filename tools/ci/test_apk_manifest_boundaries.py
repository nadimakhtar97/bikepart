import unittest
import xml.etree.ElementTree as ET

from check_apk_manifest_boundaries import (
    GuardError, check_manifest, check_backup, check_network, resource_paths,
)

DOMAINS = ("root", "file", "database", "external", "sharedpref",
           "device_root", "device_file", "device_database", "device_sharedpref")
EXCLUDES = "".join(f'<exclude domain="{domain}" path="." />' for domain in DOMAINS)


def manifest(variant):
    package = "com.nadim.bikepart" + {"debug": ".debug", "offline-staging": ".staging", "release": ""}[variant]
    debug = 'android:debuggable="true" android:networkSecurityConfig="@ref/0x7f120002"' if variant == "debug" else ""
    messaging = '<service android:name="com.nadim.bikepart.notifications.BikePartMessagingService" android:exported="false"/>' if variant == "release" else ""
    network = '<uses-permission android:name="android.permission.INTERNET"/>' if variant != "offline-staging" else ""
    return ET.fromstring(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
      <uses-sdk android:targetSdkVersion="37"/>{network}
      <application android:allowBackup="false" android:fullBackupContent="@ref/0x7f120000"
        android:dataExtractionRules="@ref/0x7f120001" {debug}>
        <provider android:name="androidx.core.content.FileProvider" android:authorities="{package}.fileprovider"
          android:exported="false" android:grantUriPermissions="true"/>{messaging}
      </application></manifest>''')


class ApkManifestBoundariesTest(unittest.TestCase):
    def test_valid_variants_require_linked_packaged_rules(self):
        for variant in ("debug", "offline-staging", "release"):
            with self.subTest(variant=variant):
                refs = check_manifest(manifest(variant), variant)
                self.assertEqual(refs["fullBackupContent"], "0x7f120000")
                self.assertEqual(refs["dataExtractionRules"], "0x7f120001")
                self.assertEqual("networkSecurityConfig" in refs, variant == "debug")

    def test_backup_reenabled_absent_reference_and_public_provider_fail(self):
        ns = "{http://schemas.android.com/apk/res/android}"
        for name, value in (("allowBackup", "true"), ("allowBackup", None),
                            ("fullBackupContent", None), ("dataExtractionRules", "false")):
            with self.subTest(name=name, value=value):
                root = manifest("debug")
                app = root.find("application")
                if value is None:
                    app.attrib.pop(ns + name)
                else:
                    app.set(ns + name, value)
                with self.assertRaises(GuardError):
                    check_manifest(root, "debug")
        root = manifest("debug")
        root.find("application/provider").set(ns + "exported", "true")
        with self.assertRaises(GuardError):
            check_manifest(root, "debug")

    def test_unsafe_release_and_offline_flags_fail(self):
        ns = "{http://schemas.android.com/apk/res/android}"
        for name in ("debuggable", "usesCleartextTraffic", "networkSecurityConfig"):
            root = manifest("release")
            root.find("application").set(ns + name, "true")
            with self.subTest(name=name), self.assertRaises(GuardError):
                check_manifest(root, "release")
        root = manifest("release")
        root.find("application/service").set(ns + "exported", "true")
        with self.assertRaises(GuardError):
            check_manifest(root, "release")
        root = manifest("offline-staging")
        ET.SubElement(root, "uses-permission", {ns + "name": "android.permission.INTERNET"})
        with self.assertRaises(GuardError):
            check_manifest(root, "offline-staging")

    def test_backup_whole_domains_on_every_transfer_path(self):
        legacy = f"<full-backup-content>{EXCLUDES}</full-backup-content>"
        modern = f"<data-extraction-rules><cloud-backup>{EXCLUDES}</cloud-backup><device-transfer>{EXCLUDES}</device-transfer></data-extraction-rules>"
        check_backup(ET.fromstring(legacy), "fullBackupContent")
        check_backup(ET.fromstring(modern), "dataExtractionRules")
        for broken in (modern.replace('<exclude domain="database" path="." />', '', 1),
                       modern.replace("<device-transfer>", "<device-transfer><include domain='file' path='.'/>"),
                       modern.replace("<device-transfer>", "<other>").replace("</device-transfer>", "</other>")):
            with self.subTest(broken=broken), self.assertRaises(GuardError):
                check_backup(ET.fromstring(broken), "dataExtractionRules")

    def test_only_loopback_is_cleartext_allowed(self):
        valid = '<network-security-config><base-config cleartextTrafficPermitted="false"/><domain-config cleartextTrafficPermitted="true"><domain includeSubdomains="false">127.0.0.1</domain></domain-config></network-security-config>'
        check_network(ET.fromstring(valid))
        for broken in (valid.replace('false', 'true', 1), valid.replace("127.0.0.1", "example.com"),
                       valid.replace('includeSubdomains="false"', 'includeSubdomains="true"'),
                       valid.replace("</network-security-config>", '<domain-config cleartextTrafficPermitted="true"><domain>example.com</domain></domain-config></network-security-config>')):
            with self.subTest(broken=broken), self.assertRaises(GuardError):
                check_network(ET.fromstring(broken))

    def test_resource_id_resolves_every_packaged_configuration(self):
        table = '''      spec resource 0x7f120000 pkg:xml/backup_rules: flags=0x0
      config (default):
        resource 0x7f120000 pkg:xml/backup_rules: t=0x03 d=0x0
          (string8) "res/xml/backup_rules.xml"
        resource 0x7f120001 pkg:xml/other: t=0x03 d=0x1
          (string8) "res/xml/other.xml"
      config (v31):
        resource 0x7f120000 pkg:xml/backup_rules: t=0x03 d=0x2
          (string8) "res/xml-v31/backup_rules.xml"'''
        self.assertEqual(resource_paths(table, "0x7f120000"),
                         {"res/xml/backup_rules.xml", "res/xml-v31/backup_rules.xml"})
        with self.assertRaises(GuardError):
            resource_paths(table, "0x7f12ffff")
        with self.assertRaises(GuardError):
            resource_paths(table.replace('t=0x03 d=0x2', 't=0x01 d=0x2'), "0x7f120000")


if __name__ == "__main__":
    unittest.main()
