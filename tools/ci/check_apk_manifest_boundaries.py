#!/usr/bin/env python3
"""Check Android's actual packaged privacy boundaries, not just source manifests."""
import argparse
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
PACKAGES = {
    "debug": "com.nadim.bikepart.debug",
    "offline-staging": "com.nadim.bikepart.staging",
    "release": "com.nadim.bikepart",
}
DOMAINS = {
    "root", "file", "database", "external", "sharedpref", "device_root",
    "device_file", "device_database", "device_sharedpref",
}
MESSAGING = "com.nadim.bikepart.notifications.BikePartMessagingService"


class GuardError(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise GuardError(message)


def attr(element, name):
    return element.get(ANDROID + name)


def check_manifest(root, variant):
    package = PACKAGES[variant]
    require(root.tag == "manifest" and root.get("package") == package, "Unexpected APK package")
    apps = root.findall("application")
    require(len(apps) == 1, "Expected a single packaged application")
    app = apps[0]
    require(attr(app, "allowBackup") == "false", "Platform backup must be explicitly disabled")
    require(attr(app, "usesCleartextTraffic") in (None, "false"), "Broad cleartext is not allowed")
    sdk = root.find("uses-sdk")
    require(sdk is not None and (attr(sdk, "targetSdkVersion") or "").isdigit()
            and int(attr(sdk, "targetSdkVersion")) >= 28, "Cannot rely on secure cleartext default")
    if variant == "release":
        require(attr(app, "debuggable") in (None, "false"), "Release must not be debuggable")
    if variant == "offline-staging":
        permissions = {attr(node, "name") for node in root if node.tag.startswith("uses-permission")}
        require(not permissions & {"android.permission.INTERNET", "android.permission.REQUEST_INSTALL_PACKAGES"},
                "Offline Staging has network or installer permission")

    providers = [p for p in app.findall("provider") if attr(p, "name") == "androidx.core.content.FileProvider"]
    require(len(providers) == 1 and attr(providers[0], "exported") == "false"
            and attr(providers[0], "grantUriPermissions") == "true"
            and attr(providers[0], "authorities") == package + ".fileprovider",
            "BikePart FileProvider must be private with scoped URI grants")
    messaging = [s for s in app.findall("service") if attr(s, "name") == MESSAGING]
    if variant == "release":
        require(len(messaging) == 1 and attr(messaging[0], "exported") == "false",
                "BikePart Release messaging service must be private")
    else:
        require(not messaging, "Messaging service is not allowed in this variant")

    names = ["fullBackupContent", "dataExtractionRules"]
    if variant == "debug":
        names.append("networkSecurityConfig")
    else:
        require(attr(app, "networkSecurityConfig") is None, "Debug network override escaped its variant")
    refs = {}
    for name in names:
        ref = re.fullmatch(r"@ref/(0x[0-9a-fA-F]{8})", attr(app, name) or "")
        require(ref is not None, f"Missing packaged resource for {name}")
        refs[name] = ref.group(1).lower()
    return refs


def check_exclusions(root):
    require(all(node.tag == "exclude" for node in root), "Unexpected raw backup rule")
    blocked = {node.get("domain") for node in root if node.get("path") == "."}
    require(DOMAINS <= blocked, "Raw backup or transfer domain is not wholly excluded")


def check_backup(root, name):
    if name == "fullBackupContent":
        require(root.tag == "full-backup-content", "Unexpected legacy backup XML")
        check_exclusions(root)
    else:
        require(root.tag == "data-extraction-rules", "Unexpected data extraction XML")
        require(sorted(child.tag for child in root) == ["cloud-backup", "device-transfer"],
                "Both cloud and device transfer exclusions are required")
        for child in root:
            check_exclusions(child)


def check_network(root):
    require(root.tag == "network-security-config"
            and sorted(child.tag for child in root) == ["base-config", "domain-config"],
            "Debug network configuration must have only the base and loopback exceptions")
    base = root.find("base-config")
    domain = root.find("domain-config")
    require(base.attrib == {"cleartextTrafficPermitted": "false"} and not list(base),
            "Debug base must deny cleartext")
    require(domain.attrib == {"cleartextTrafficPermitted": "true"}
            and len(domain) == 1 and domain[0].tag == "domain"
            and domain[0].attrib == {"includeSubdomains": "false"}
            and (domain[0].text or "").strip() == "127.0.0.1" and not list(domain[0]),
            "Only exact loopback may use cleartext")


def resource_paths(table, resource_id):
    """Resolve the manifest's actual numeric reference, including all resource qualifiers."""
    lines = table.splitlines()
    paths = set()
    for index, line in enumerate(lines):
        if not re.match(r"\s*resource " + re.escape(resource_id) + r"\s", line, re.IGNORECASE):
            continue
        require(re.search(r"\bt=0x03\b", line) is not None and index + 1 < len(lines),
                "Manifest resource is not a packaged XML path")
        match = re.fullmatch(r'\s*\(string(?:8|16)\) "(res/[^"\r\n]+\.xml)"\s*', lines[index + 1])
        require(match is not None and ".." not in match.group(1).split("/"),
                "Cannot resolve manifest resource path")
        paths.add(match.group(1))
    require(bool(paths), "Manifest resource ID is missing from the APK")
    return paths


def read(*args):
    return subprocess.check_output(args, text=True)


def check_apk(apk, variant, aapt, apkanalyzer):
    refs = check_manifest(ET.fromstring(read(apkanalyzer, "manifest", "print", apk)), variant)
    table = read(aapt, "dump", "--values", "resources", apk)
    for name, reference in refs.items():
        for path in resource_paths(table, reference):
            root = ET.fromstring(read(apkanalyzer, "resources", "xml", "--file", path, apk))
            if name == "networkSecurityConfig":
                check_network(root)
            else:
                check_backup(root, name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("variant", choices=PACKAGES)
    parser.add_argument("apk")
    parser.add_argument("aapt")
    parser.add_argument("apkanalyzer")
    args = parser.parse_args()
    try:
        check_apk(args.apk, args.variant, args.aapt, args.apkanalyzer)
    except (GuardError, ET.ParseError, OSError, subprocess.CalledProcessError) as error:
        print(f"APK boundary check failed: {error}", file=sys.stderr)
        return 1
    print(f"{args.variant} APK privacy boundaries verified")
    return 0


if __name__ == "__main__":
    sys.exit(main())
