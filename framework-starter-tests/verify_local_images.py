"""Validate local container alternatives before updating the integration-test pins."""
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

TESTS = Path(__file__).resolve().parent
POM = TESTS / "pom.xml"
VARIANTS = {"rabbitmq": "-management", "redis": ""}


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).strip()


def choose_image(service, pinned, available, compatible):
    """Prefer the pin, then numeric releases of the same repository and variant."""
    pattern = re.compile(rf"{service}:(\d+)\.(\d+)\.(\d+){VARIANTS[service]}")
    if not pattern.fullmatch(pinned):
        raise ValueError(f"Unsupported {service} pin: {pinned}")
    candidates = []
    for image in available:
        match = pattern.fullmatch(image)
        if match:
            version = tuple(map(int, match.groups()))
            candidates.append((image == pinned, version, image))
    for _, _, image in sorted(candidates, reverse=True):
        if compatible(image):
            return image
    return None


def check_reports(images):
    checked = set()
    for source in TESTS.glob("*/src/test/java/**/*IT.java"):
        module = source.relative_to(TESTS).parts[0]
        reports = TESTS / module / "target/failsafe-reports"
        report, = reports.glob(f"TEST-*.{source.stem}.xml")
        suite = ET.parse(report).getroot()
        if not int(suite.get("tests")) or any(int(suite.get(k)) for k in ("skipped", "errors", "failures")):
            raise RuntimeError(f"Incomplete integration test: {report}")
        for key, image in images.items():
            if f'"{key}"' in source.read_text():
                prop = suite.find(f"properties/property[@name='{key}']")
                if prop is None or prop.get("value") != image:
                    raise RuntimeError(f"Unexpected {key} in {report}")
                checked.add(key)
    if checked != set(images):
        raise RuntimeError("Missing container test coverage")


def main():
    original = POM.read_text()
    properties = ET.fromstring(original).find("{*}properties")
    platform = docker("version", "--format", "{{.Server.Os}}/{{.Server.Arch}}")
    tags = docker("image", "ls", "--format", "{{.Repository}}:{{.Tag}}").splitlines()

    def compatible(image):
        return docker("image", "inspect", "--format", "{{.Os}}/{{.Architecture}}", image) == platform

    updated = original
    images = {}
    for service in VARIANTS:
        key = f"test.{service}.image"
        pin = properties.findtext(f"{{*}}{key}")
        image = choose_image(service, pin, tags, compatible)
        if image is None:
            print(f"No compatible local {service} image, pulling {pin}", flush=True)
            subprocess.run(["docker", "pull", "--platform", platform, pin], check=True)
            image = pin
        print(f"{key} ({platform}): {pin} -> {image}", flush=True)
        images[key] = image
        updated = updated.replace(f"<{key}>{pin}</{key}>", f"<{key}>{image}</{key}>")

    overrides = [f"-D{k}={v}" for k, v in images.items()]
    subprocess.run(["mvn", "-Pintegration-tests", *overrides, "clean", "verify"],
                   cwd=TESTS.parent, check=True)
    check_reports(images)
    if updated != original:
        if POM.read_text() != original:
            raise RuntimeError("Test POM changed during verification, refusing to overwrite it")
        POM.write_text(updated)
        print(f"Updated validated pins in {POM}")


if __name__ == "__main__":
    main()
