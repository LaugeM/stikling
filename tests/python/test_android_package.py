"""Tests for the Android app's package: permissions, dependencies and manifest flags that F-Droid cares about.

Run from the repository root with: python -m unittest
"""
import pathlib
import re
import tomllib
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
ANDROID = ROOT / "android"
MANIFEST = ANDROID / "app" / "src" / "main" / "AndroidManifest.xml"
VERSIONS_TOML = ANDROID / "gradle" / "libs.versions.toml"
SETTINGS_GRADLE = ANDROID / "settings.gradle.kts"

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

# The only permissions the app may ask for. A new permission must be added here on purpose
# and explained in the pull request.
ALLOWED_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.RECEIVE_BOOT_COMPLETED",
}

# Group and plugin id prefixes that would tie the app to Google Play Services, Firebase or ML Kit,
# which F-Droid cannot build.
FORBIDDEN_PREFIXES = (
    "com.google.android.gms",
    "com.google.firebase",
    "com.google.mlkit",
    "com.google.android.play",
    "com.crashlytics",
)

# Repository declarations that would pull dependencies from somewhere F-Droid cannot reach.
FORBIDDEN_REPOSITORIES = ("maven {", "maven(", "jcenter()", "mavenLocal()", "flatDir")


def read_manifest():
    return ET.parse(MANIFEST).getroot()


def find_build_gradle_files():
    return [
        path
        for path in ANDROID.rglob("build.gradle.kts")
        if "build" not in path.relative_to(ANDROID).parts
    ]


class ManifestPermissions(unittest.TestCase):
    def test_only_allowed_permissions_are_requested(self):
        root = read_manifest()
        requested = {
            element.get(ANDROID_NS + "name")
            for element in root.iter("uses-permission")
        }
        new = requested - ALLOWED_PERMISSIONS
        if new:
            self.fail(
                f"Permission(s) {sorted(new)} not in ALLOWED_PERMISSIONS. "
                "A new permission must be added to the set on purpose and explained in the pull request."
            )


class ForbiddenDependencies(unittest.TestCase):
    def test_no_forbidden_groups_in_version_catalog(self):
        with open(VERSIONS_TOML, "rb") as file:
            catalog = tomllib.load(file)
        offenders = []
        for name, entry in catalog.get("libraries", {}).items():
            module = entry.get("module", "")
            group = module.split(":")[0] if ":" in module else entry.get("group", module)
            if group.startswith(FORBIDDEN_PREFIXES):
                offenders.append(f"library {name} ({module})")
        for name, entry in catalog.get("plugins", {}).items():
            plugin_id = entry.get("id", "")
            if plugin_id.startswith(FORBIDDEN_PREFIXES):
                offenders.append(f"plugin {name} ({plugin_id})")
        if offenders:
            self.fail(
                "Forbidden dependencies in libs.versions.toml: "
                + ", ".join(offenders)
                + ". These tie the app to Google Play Services, Firebase or ML Kit, which F-Droid cannot build."
            )

    def test_no_forbidden_groups_in_build_gradle_files(self):
        # A Maven coordinate in a Kotlin DSL file looks like "group:artifact" or "group:artifact:version".
        coordinate = re.compile(r'"([a-zA-Z][a-zA-Z0-9_.]*):([a-zA-Z0-9_.-]+)(?::[a-zA-Z0-9_.-]+)?"')
        offenders = []
        for path in find_build_gradle_files():
            text = path.read_text(encoding="utf-8")
            for match in coordinate.finditer(text):
                if match.group(1).startswith(FORBIDDEN_PREFIXES):
                    offenders.append(f"{path.relative_to(ROOT)}: {match.group(0)}")
        if offenders:
            self.fail(
                "Forbidden dependencies in build.gradle.kts: "
                + ", ".join(offenders)
                + ". These tie the app to Google Play Services, Firebase or ML Kit, which F-Droid cannot build."
            )


class Repositories(unittest.TestCase):
    def test_only_google_and_maven_central(self):
        text = SETTINGS_GRADLE.read_text(encoding="utf-8")
        for forbidden in FORBIDDEN_REPOSITORIES:
            if forbidden in text:
                self.fail(
                    f"settings.gradle.kts contains {forbidden!r}. "
                    "Only google(), mavenCentral() and gradlePluginPortal() are allowed "
                    "so F-Droid can build the app without extra repositories."
                )


class ManifestFlags(unittest.TestCase):
    def test_no_cleartext_debuggable_or_backup_without_rules(self):
        root = read_manifest()
        application = root.find("application")
        self.assertIsNotNone(application, "The manifest has no <application> element.")
        if application.get(ANDROID_NS + "usesCleartextTraffic") == "true":
            self.fail('android:usesCleartextTraffic="true" allows unencrypted network traffic.')
        if application.get(ANDROID_NS + "debuggable") == "true":
            self.fail('android:debuggable="true" must not ship in the manifest.')
        if (
            application.get(ANDROID_NS + "allowBackup") == "true"
            and application.get(ANDROID_NS + "dataExtractionRules") is None
        ):
            self.fail(
                'android:allowBackup="true" without android:dataExtractionRules '
                "backs up app data with no rules governing what is included."
            )


class ExportedComponents(unittest.TestCase):
    def test_components_with_intent_filters_declare_exported(self):
        root = read_manifest()
        application = root.find("application")
        self.assertIsNotNone(application, "The manifest has no <application> element.")
        for tag in ("activity", "service", "receiver", "provider"):
            for element in application.iter(tag):
                if element.find("intent-filter") is not None and element.get(ANDROID_NS + "exported") is None:
                    name = element.get(ANDROID_NS + "name", "(unnamed)")
                    self.fail(
                        f"<{tag}> {name} has an intent-filter but no android:exported. "
                        "Android 12 and later refuse to install an app like that."
                    )


if __name__ == "__main__":
    unittest.main()
