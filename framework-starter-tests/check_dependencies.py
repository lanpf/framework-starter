"""Check direct Java imports against Maven's resolved artifacts and each module's own POM."""
from functools import lru_cache
from pathlib import Path
import re
import xml.etree.ElementTree as ET
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
REPORT = "target/verification-dependencies.txt"
IMPORT = re.compile(r"^import (?:static )?([\w.]+)(?:\.\*)?;", re.MULTILINE)


def dependencies(module):
    return {(dep.findtext("{*}groupId"), dep.findtext("{*}artifactId")): dep.findtext("{*}scope", "compile")
            for dep in ET.parse(module / "pom.xml").findall("{*}dependencies/{*}dependency")}


@lru_cache(None)
def classes(path):
    with ZipFile(path) as jar:
        return {name[:-6].replace("/", ".").replace("$", ".") for name in jar.namelist()
                if name.endswith(".class")}


def artifacts(module):
    for line in (module / REPORT).read_text().splitlines():
        parts = line.strip().split(":")
        if len(parts) < 6 or parts[2] != "jar":
            continue
        path = re.split(r":(?:compile|test|runtime|provided|system):", line, maxsplit=1)[1]
        yield (parts[0], parts[1]), Path(path.split("\x1b")[0].split(" -- module")[0].strip())


def imports(module, source):
    names = set()
    local = set()
    for tree in ("main", "test") if source == "test" else ("main",):
        base = module / "src" / tree / "java"
        for file in base.rglob("*.java"):
            local.add(".".join(file.relative_to(base).with_suffix("").parts))
            if tree == source:
                code = file.read_text()
                names.update(IMPORT.findall(code))
                if "@Slf4j" in code:
                    names.add("org.slf4j.Logger")
    return {name for name in names if not name.startswith("java.")
            and not any(name == item or name.startswith(item + ".") for item in local)}


def check(module, source):
    direct = dependencies(module)
    names = imports(module, source)
    missing = set()
    for coordinate, path in artifacts(module):
        types = classes(path)
        used = {name for name in names if name in types or name.rpartition(".")[0] in types}
        names -= used
        if used and (coordinate not in direct or
                     (source == "main" and direct[coordinate] not in ("compile", "provided"))):
            missing.add(":".join(coordinate))
    return sorted(missing), sorted(names)


def modules():
    for pom in sorted(ROOT.glob("framework-starter-*/pom.xml")):
        if (pom.parent / "src/main/java").is_dir():
            yield pom.parent
    for pom in sorted((ROOT / "framework-starter-tests").glob("*/pom.xml")):
        yield pom.parent


def verify_all():
    failures = 0
    for module in modules():
        if (module / "src/main/java").is_dir():
            for (group, artifact), scope in dependencies(module).items():
                if scope == "test":
                    continue
                if (artifact.startswith("framework-starter-") or
                        (group != "com.cloud" and scope != "provided")):
                    print(module.name, "unexpected production dependency", group, artifact, scope)
                    failures += 1
        for source in ("main", "test"):
            missing, unknown = check(module, source)
            if missing or unknown:
                print(module.name, source, "missing", missing, "unresolved", unknown)
                failures += 1
    if failures:
        raise SystemExit(1)
    print("Direct import checks passed")


if __name__ == "__main__":
    verify_all()
