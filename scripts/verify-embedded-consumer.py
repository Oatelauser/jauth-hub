"""Prepare and test the standalone example distributed with the embedded Maven bundle."""

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from xml.etree import ElementTree as ET
from zipfile import ZipFile


REPOSITORY_ROOT = Path(__file__).resolve().parent.parent
MAVEN_NAMESPACE = "http://maven.apache.org/POM/4.0.0"
GROUP_ID = "io.github.oatelauser.jauth"
GROUP_PATH = Path(*GROUP_ID.split("."))
REPOSITORY_ID = "jauth-embedded-bundle"
LIBRARIES = ("auth-core", "auth-jdbc", "auth-spring", "auth-embedded", "auth-embedded-starter")
WRAPPER_FILES = ("mvnw", "mvnw.cmd", ".mvn/wrapper/maven-wrapper.properties")
INTEGRATION_TESTS = (
    "io.github.oatelauser.embeddedexample.EmbeddedExampleIntegrationTest",
    "io.github.oatelauser.starterexample.EmbeddedStarterIntegrationTest",
)


def maven(element):
    return f"{{{MAVEN_NAMESPACE}}}{element}"


def field(parent, name, value=None):
    element = parent.find(maven(name))
    if element is None:
        element = ET.SubElement(parent, maven(name))
    element.text = value
    return element


def bundle_version(bundle):
    metadata = (bundle / "BUILD-INFO.txt").read_text(encoding="utf-8")
    versions = re.findall(r"^Version: (\S+)$", metadata, re.M)
    commits = re.findall(r"^Source: ([0-9a-f]{40})$", metadata, re.M)
    if len(versions) != 1 or len(commits) != 1:
        raise ValueError("Expected one embedded version and source commit in BUILD-INFO.txt.")
    version = versions[0]
    stable_version = re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version)
    commit_version = re.fullmatch(rf"[A-Za-z0-9][A-Za-z0-9._-]*-embed\.g{commits[0][:16]}", version)
    if not stable_version and not commit_version:
        raise ValueError("Expected a stable embedded version or a candidate matching the recorded source commit.")
    return version


def prepare_example(bundle, version, source_root):
    source = source_root / "example-embedded"
    example = bundle / "example"
    example.mkdir()
    shutil.copytree(source / "src", example / "src")
    for name in WRAPPER_FILES:
        destination = example / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source_root / name, destination)

    source_parent = ET.parse(source_root / "pom.xml").getroot().find(maven("parent"))
    pom = ET.parse(source / "pom.xml").getroot()
    parent = pom.find(maven("parent"))
    field(parent, "groupId", source_parent.findtext(maven("groupId")))
    field(parent, "artifactId", source_parent.findtext(maven("artifactId")))
    field(parent, "version", source_parent.findtext(maven("version")))
    field(parent, "relativePath")
    field(pom, "groupId", "example.jauth")
    field(pom, "version", "1.0.0")
    properties = field(pom, "properties")
    field(properties, "java.version", "25")
    field(properties, "maven.compiler.release", "25")

    embedded = next(
        dependency
        for dependency in pom.find(maven("dependencies"))
        if dependency.findtext(maven("artifactId")) == "auth-embedded-starter"
    )
    field(embedded, "groupId", GROUP_ID)
    field(embedded, "version", version)
    repository = field(field(pom, "repositories"), "repository")
    field(repository, "id", REPOSITORY_ID)
    field(repository, "url", "${env.JAUTH_MAVEN_REPOSITORY_URL}")
    field(field(repository, "releases"), "checksumPolicy", "fail")
    field(field(repository, "snapshots"), "enabled", "false")
    field(pom.find(maven("build")), "finalName", "example-embedded")

    ET.register_namespace("", MAVEN_NAMESPACE)
    ET.register_namespace("xsi", "http://www.w3.org/2001/XMLSchema-instance")
    ET.indent(pom, space="  ")
    ET.ElementTree(pom).write(example / "pom.xml", encoding="utf-8", xml_declaration=True)


def seed_third_party_dependencies(source, destination):
    if not source.is_dir() or source in destination.parents:
        raise ValueError("Choose a Maven cache directory outside the smoke-test workspace.")

    def ignore_project_group(directory, children):
        relative = Path(directory).relative_to(source)
        if relative == GROUP_PATH.parent and GROUP_PATH.name in children:
            return [GROUP_PATH.name]
        return []

    shutil.copytree(source, destination, ignore=ignore_project_group)


def artifact_file(artifact, version, extension):
    return GROUP_PATH / artifact / version / f"{artifact}-{version}.{extension}"


def verify_resolved_artifact(bundle_repository, local_repository, relative):
    expected = (bundle_repository / relative).read_bytes()
    resolved = local_repository / relative
    if resolved.read_bytes() != expected:
        raise ValueError(f"Resolved artifact differs from the bundle: {relative}")
    origin = resolved.with_name("_remote.repositories").read_text(encoding="utf-8").splitlines()
    if f"{resolved.name}>{REPOSITORY_ID}=" not in origin:
        raise ValueError(f"Artifact did not resolve from the bundle repository: {relative}")
    return expected


def verify_consumer(bundle, version, seed_cache):
    bundle_repository = bundle / "repository"
    with tempfile.TemporaryDirectory(prefix="jauth-") as temporary:
        work = Path(temporary)
        local_repository = work / "repo"
        if seed_cache is not None:
            seed_third_party_dependencies(seed_cache, local_repository)
        example = work / "example"
        shutil.copytree(bundle / "example", example)
        environment = os.environ.copy()
        environment["JAUTH_MAVEN_REPOSITORY_URL"] = bundle_repository.as_uri()
        wrapper = [str(example / "mvnw.cmd")] if os.name == "nt" else ["sh", str(example / "mvnw")]
        options = ["-B", "-ntp", f"-Dmaven.repo.local={local_repository}"]
        if seed_cache is not None:
            options.extend(["-o", "-Daether.offline.protocols=file"])
        subprocess.run(
            [*wrapper, *options, "package"],
            cwd=example,
            env=environment,
            check=True,
        )

        verify_resolved_artifact(bundle_repository, local_repository, artifact_file("jauth-hub", version, "pom"))
        with ZipFile(example / "target/example-embedded.jar") as application:
            for artifact in LIBRARIES:
                verify_resolved_artifact(bundle_repository, local_repository, artifact_file(artifact, version, "pom"))
                jar = artifact_file(artifact, version, "jar")
                expected = verify_resolved_artifact(bundle_repository, local_repository, jar)
                if application.read(f"BOOT-INF/lib/{jar.name}") != expected:
                    raise ValueError(f"Packaged example contains a different library: {jar.name}")

        reports = example / "target" / "surefire-reports"
        total_tests = 0
        for suite in INTEGRATION_TESTS:
            report = ET.parse(reports / f"TEST-{suite}.xml").getroot()
            tests = int(report.get("tests", "0"))
            if tests == 0 or any(report.get(status) != "0" for status in ("failures", "errors", "skipped")):
                raise ValueError(f"The standalone consumer did not pass all tests in {suite}.")
            total_tests += tests
        print(
            f"Standalone consumer passed {total_tests} integration tests "
            f"using {GROUP_ID}:auth-embedded-starter:{version}."
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle_directory", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--prepare-only", action="store_true", help="Generate the example in the bundle directory.")
    mode.add_argument("--seed-maven-cache", type=Path, help="Copy cached third-party artifacts for an offline build.")
    parser.add_argument("--source-root", type=Path, help="Use a source snapshot when preparing the example.")
    args = parser.parse_args()
    if args.source_root and not args.prepare_only:
        parser.error("--source-root requires --prepare-only.")
    bundle = args.bundle_directory.resolve()
    try:
        version = bundle_version(bundle)
        if args.prepare_only:
            source_root = args.source_root.resolve() if args.source_root else REPOSITORY_ROOT
            prepare_example(bundle, version, source_root)
        else:
            seed_cache = args.seed_maven_cache.resolve() if args.seed_maven_cache else None
            verify_consumer(bundle, version, seed_cache)
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")
    except subprocess.CalledProcessError as error:
        parser.exit(error.returncode)


if __name__ == "__main__":
    main()
