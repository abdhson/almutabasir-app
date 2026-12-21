#!/usr/bin/env python3
"""Reject legacy branding in Android user-facing resources and identity text."""

import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FORBIDDEN = (
    "nanoMuse",
    "nanomuse",
    "NanoMuse",
    "nano-muse",
    "nano_muse",
    "نانو موس",
    "نانو موسى",
    "nanomuse.cn",
)


def check_text(label: str, text: str, errors: list[str]) -> None:
    for token in FORBIDDEN:
        if token in text:
            errors.append(f"{label}: forbidden branding token {token!r}")


def main() -> int:
    errors: list[str] = []
    for path in sorted((ROOT / "android/src/android/app/src/main/res").glob("values*/strings.xml")):
        try:
            ET.parse(path)
        except ET.ParseError as exc:
            errors.append(f"{path}: invalid XML: {exc}")
            continue
        for node in ET.parse(path).getroot().iter("string"):
            check_text(f"{path}:{node.attrib.get('name', '?')}", "".join(node.itertext()), errors)

    visible_files = (
        ROOT
        / "android/src/android/app/src/main/java/com/openminis/app/ui/settings/SettingsScreen.kt",
        ROOT / "android/src/android/app/src/main/java/com/openminis/app/ui/settings/AboutScreen.kt",
        ROOT
        / "android/src/android/app/src/main/java/io/github/nanomuse/ui/onboarding/FirstRunSetup.kt",
        ROOT
        / "android/src/android/app/src/main/java/com/openminis/app/ui/cloud/CloudSignInScreen.kt",
        ROOT / "android/src/android/app/src/main/java/com/openminis/app/agent/SoulStore.kt",
    )
    for path in visible_files:
        if not path.exists():
            continue
        for line_no, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            stripped = line.strip()
            # Package names, imports, comments, preference keys, and storage paths are
            # compatibility identifiers, not user-facing branding.
            if stripped.startswith(("//", "/*", "*", "import ", "package ")):
                continue
            code = line.split("//", 1)[0]
            if any(
                marker in code
                for marker in (
                    "io.github.nanomuse",
                    "nanomuse_",
                    "/nanoMuse",
                    "NanoMuseCloud",
                    "PREFS",
                )
            ):
                continue
            check_text(f"{path}:{line_no}", code, errors)

    if errors:
        print("ALMUTABASIR branding guard failed:")
        print("\n".join(f"- {error}" for error in errors))
        return 1
    print("ALMUTABASIR branding guard passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
