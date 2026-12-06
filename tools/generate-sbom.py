#!/usr/bin/env python3
"""Generate a deterministic SPDX 2.3 SBOM for the MLib release artifacts.

The component inventory mirrors docs/third-party.md and is filtered by target
platform so an Android SBOM never lists desktop-only runtimes (libmpv, SQLite
JDBC, JNA, java-keyring, jaudiotagger, Nucleus, Commons Compress), and vice
versa. File digests are computed from the artifacts passed with --artifact so
the SBOM describes the exact bytes that are published. Set SOURCE_DATE_EPOCH for
reproducible creation timestamps.
"""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import sys

sys.dont_write_bytecode = True

COMMON_COMPONENTS = [
    ("TDLib", "BSL-1.0"),
    ("OpenSSL", "Apache-2.0"),
    ("Kotlin", "Apache-2.0"),
    ("kotlinx.coroutines", "Apache-2.0"),
    ("Compose Multiplatform / Jetpack Compose", "Apache-2.0"),
    ("Fluent Emoji artwork", "MIT"),
    ("SQLite", "LicenseRef-PublicDomain"),
    ("ZXing core", "Apache-2.0"),
    ("libphonenumber", "Apache-2.0"),
]

ANDROID_COMPONENTS = [
    ("AndroidX / Media3", "Apache-2.0"),
    ("Coil", "Apache-2.0"),
    ("Haze / Haze Glass", "Apache-2.0"),
]

DESKTOP_COMPONENTS = [
    ("Skiko", "Apache-2.0"),
    ("libmpv / FFmpeg desktop runtime", "LGPL-2.1-or-later"),
    ("SQLite JDBC", "Apache-2.0"),
    ("JNA / JNA Platform", "Apache-2.0 OR LGPL-2.1-or-later"),
    ("java-keyring", "BSD-3-Clause"),
    ("jaudiotagger", "LGPL-2.1-or-later"),
    ("Nucleus media-control", "MIT"),
    ("Apache Commons Compress", "Apache-2.0"),
    ("JSON-java", "LicenseRef-PublicDomain"),
]

PLATFORM_COMPONENTS = {
    "android": COMMON_COMPONENTS + ANDROID_COMPONENTS,
    "desktop": COMMON_COMPONENTS + DESKTOP_COMPONENTS,
    "all": COMMON_COMPONENTS + ANDROID_COMPONENTS + DESKTOP_COMPONENTS,
}


def sha256(path):
    value = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            value.update(chunk)
    return value.hexdigest()


def created_timestamp():
    epoch = os.environ.get("SOURCE_DATE_EPOCH")
    if epoch:
        moment = datetime.datetime.fromtimestamp(int(epoch), datetime.timezone.utc)
    else:
        moment = datetime.datetime.now(datetime.timezone.utc)
    return moment.strftime("%Y-%m-%dT%H:%M:%SZ")


def slug(value):
    cleaned = "".join(ch if ch.isalnum() else "-" for ch in value)
    return "-".join(part for part in cleaned.split("-") if part)


def build(version, platform, artifacts):
    document = {
        "spdxVersion": "SPDX-2.3",
        "dataLicense": "CC0-1.0",
        "SPDXID": "SPDXRef-DOCUMENT",
        "name": f"MLib-{version}-{platform}",
        "documentNamespace": f"https://github.com/ginjeira/MLib/sbom/{version}/{platform}",
        "creationInfo": {
            "created": created_timestamp(),
            "creators": ["Tool: mlib-generate-sbom.py"],
        },
        "documentDescribes": ["SPDXRef-Package-MLib"],
        "packages": [
            {
                "SPDXID": "SPDXRef-Package-MLib",
                "name": "MLib",
                "versionInfo": version,
                "downloadLocation": "NOASSERTION",
                "filesAnalyzed": True,
                "licenseConcluded": "MIT",
                "licenseDeclared": "MIT",
                "copyrightText": "Copyright (c) 2026 MLib contributors",
            }
        ],
        "files": [],
        "relationships": [],
        "hasExtractedLicensingInfos": [
            {
                "licenseId": "LicenseRef-PublicDomain",
                "extractedText": "Public domain / SQLite blessing.",
                "name": "Public domain",
            }
        ],
        "documentComment": (
            f"Component inventory mirrors docs/third-party.md for the {platform} "
            "artifacts. Resolved JVM dependency versions are listed in the APK "
            "asset OSS-LICENSES.txt."
        ),
    }

    for name, license_id in PLATFORM_COMPONENTS[platform]:
        document["packages"].append(
            {
                "SPDXID": f"SPDXRef-Package-{slug(name)}",
                "name": name,
                "downloadLocation": "NOASSERTION",
                "filesAnalyzed": False,
                "licenseConcluded": license_id,
                "licenseDeclared": license_id,
                "copyrightText": "NOASSERTION",
            }
        )

    for artifact in artifacts:
        path = Path(artifact)
        if not path.is_file():
            raise SystemExit(f"SBOM artifact is missing: {path}")
        file_id = f"SPDXRef-File-{slug(path.name)}"
        document["files"].append(
            {
                "SPDXID": file_id,
                "fileName": path.name,
                "checksums": [{"algorithm": "SHA256", "checksumValue": sha256(path)}],
                "licenseConcluded": "NOASSERTION",
                "copyrightText": "NOASSERTION",
            }
        )
        document["relationships"].append(
            {
                "spdxElementId": "SPDXRef-Package-MLib",
                "relationshipType": "CONTAINS",
                "relatedSpdxElement": file_id,
            }
        )

    return document


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--platform", choices=PLATFORM_COMPONENTS, default="android")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--artifact", action="append", default=[], required=True)
    args = parser.parse_args()
    document = build(args.version, args.platform, args.artifact)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(document, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    print(args.output)


if __name__ == "__main__":
    main()
