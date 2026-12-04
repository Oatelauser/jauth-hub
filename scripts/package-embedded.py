"""Assemble an embedded Maven file repository, frontend, and standalone example."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile


ROOT = Path(__file__).resolve().parents[1]
MAVEN_NAMESPACE = "http://maven.apache.org/POM/4.0.0"
NAMESPACES = {"m": MAVEN_NAMESPACE}
GROUP = "io.github.oatelauser.jauth"
MODULES = ("auth-core", "auth-jdbc", "auth-spring", "auth-embedded", "auth-embedded-starter")


def checkout_snapshot(source, commit):
    archive = source.parent / "source.zip"
    subprocess.run(
        ["git", "archive", "--format=zip", "--output", str(archive), commit],
        cwd=ROOT,
        check=True,
    )
    with zipfile.ZipFile(archive) as snapshot:
        snapshot.extractall(source)


def bundle_version(source, commit, release_tag):
    parent_pom = source / "pom.xml"
    parent = ET.parse(parent_pom)
    version_element = parent.find("m:version", NAMESPACES)
    if version_element is None or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", version_element.text or ""):
        raise ValueError("The JAuth reactor must declare a concrete Maven version")
    base_version = version_element.text
    if release_tag is not None:
        if release_tag != f"v{base_version}":
            raise ValueError(f"Release tag {release_tag} does not match reactor version {base_version}")
        return base_version

    ET.register_namespace("", MAVEN_NAMESPACE)
    ET.register_namespace("xsi", "http://www.w3.org/2001/XMLSchema-instance")
    # Keep nested Maven paths usable under the Windows path limit. BUILD-INFO carries the full SHA.
    version = f"{base_version.removesuffix('-SNAPSHOT')}-embed.g{commit[:16]}"
    version_element.text = version
    parent.write(parent_pom, encoding="UTF-8", xml_declaration=True)

    for module in parent.findall("m:modules/m:module", NAMESPACES):
        path = source / module.text / "pom.xml"
        pom = ET.parse(path)
        inherited = pom.find("m:parent/m:version", NAMESPACES)
        if inherited is None or inherited.text != base_version:
            raise ValueError(f"Unexpected inherited version in {module.text}/pom.xml")
        inherited.text = version
        pom.write(path, encoding="UTF-8", xml_declaration=True)
    return version


def package_modules(source, offline):
    command = [str(source / "mvnw.cmd")] if os.name == "nt" else ["sh", str(source / "mvnw")]
    if offline:
        command.append("-o")
    subprocess.run(
        [*command, "-B", "-ntp", "-pl", "auth-embedded-starter", "-am", "-DskipTests", "package"],
        cwd=source,
        check=True,
    )


def digest(path, algorithm):
    with path.open("rb") as contents:
        return hashlib.file_digest(contents, algorithm).hexdigest()


def add_maven_file(source, target):
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)
    target.with_name(target.name + ".sha1").write_text(digest(target, "sha1") + "\n", encoding="ascii")


def assemble_repository(source, bundle, version):
    group = bundle / "repository" / Path(*GROUP.split("."))
    parent = group / "jauth-hub" / version
    add_maven_file(source / "pom.xml", parent / f"jauth-hub-{version}.pom")
    for artifact in MODULES:
        coordinate = f"{artifact}-{version}"
        target = group / artifact / version
        add_maven_file(source / artifact / "pom.xml", target / f"{coordinate}.pom")
        jar = source / artifact / "target" / f"{coordinate}.jar"
        add_maven_file(jar, target / jar.name)


def assemble_bundle(bundle, source, version, commit, frontend):
    assemble_repository(source, bundle, version)
    shutil.copytree(frontend, bundle / "frontend")
    build_info = [f"Source: {commit}", f"Version: {version}"]
    (bundle / "BUILD-INFO.txt").write_text("\n".join(build_info) + "\n", encoding="utf-8")
    source_url = f"https://github.com/Oatelauser/jauth-hub/blob/{commit}"
    guide = (source / "docs" / "EMBEDDED_MAVEN.md").read_text(encoding="utf-8")
    guide = guide.replace("(LOCAL_ACCOUNT_SETUP.md)", f"({source_url}/docs/LOCAL_ACCOUNT_SETUP.md)")
    guide = guide.replace("(../example-embedded/README.md", f"({source_url}/example-embedded/README.md")
    (bundle / "README.md").write_text(guide, encoding="utf-8")
    subprocess.run(
        [
            sys.executable,
            str(ROOT / "scripts" / "verify-embedded-consumer.py"),
            str(bundle),
            "--prepare-only",
            "--source-root",
            str(source),
        ],
        cwd=ROOT,
        check=True,
    )
    files = sorted(path for path in bundle.rglob("*") if path.is_file())
    with (bundle / "SHA256SUMS").open("w", encoding="utf-8", newline="\n") as manifest:
        for path in files:
            manifest.write(f"{digest(path, 'sha256')}  {path.relative_to(bundle).as_posix()}\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--frontend", type=Path, default=ROOT / "frontend" / "dist")
    parser.add_argument("--offline", action="store_true", help="Use the already populated Maven cache for packaging")
    parser.add_argument("--release-tag", help="Use the stable reactor version for a matching local Git tag")
    args = parser.parse_args()
    output = args.output.resolve()
    if output.exists():
        parser.error(f"Choose a new output directory: {output}")
    if not (args.frontend / "index.html").is_file():
        parser.error("Build the Vue frontend before assembling the bundle")

    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if args.release_tag is not None:
        if not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", args.release_tag):
            parser.error("--release-tag requires a vMAJOR.MINOR.PATCH tag")
        tag_commit = subprocess.run(
            ["git", "rev-parse", "--verify", f"refs/tags/{args.release_tag}^{{commit}}"],
            cwd=ROOT,
            text=True,
            capture_output=True,
        )
        if tag_commit.returncode != 0 or tag_commit.stdout.strip() != commit:
            parser.error("--release-tag must point to HEAD")

    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="embed-", dir=output.parent) as directory:
        source = Path(directory) / "source"
        staging = Path(directory) / "bundle"
        checkout_snapshot(source, commit)
        try:
            version = bundle_version(source, commit, args.release_tag)
        except ValueError as error:
            parser.error(str(error))
        package_modules(source, args.offline)
        assemble_bundle(staging, source, version, commit, args.frontend.resolve())
        staging.rename(output)
    print(f"{GROUP}:auth-embedded-starter:{version}\n{output}")


if __name__ == "__main__":
    main()
