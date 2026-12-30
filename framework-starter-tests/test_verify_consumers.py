import tempfile
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET
from unittest.mock import patch
from zipfile import ZipFile

from check_dependencies import REPORT, check
from verify_consumers import check_outbox_classpath, create_project, verify


class ConsumerChecksTest(unittest.TestCase):
    def test_outbox_rejects_broker_and_mapping_dependencies(self):
        required = [Path("framework-starter-outbox-1.jar"), Path("framework-message-1.jar")]
        check_outbox_classpath(required)
        for artifact in ("framework-starter-message-rabbitmq", "spring-amqp", "spring-rabbit",
                         "amqp-client", "mapstruct", "framework-core"):
            with self.subTest(artifact=artifact), self.assertRaisesRegex(ValueError, artifact):
                check_outbox_classpath([*required, Path(f"{artifact}-1.jar")])

    def test_consumer_imports_both_boms_at_the_build_version(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            create_project(base, "2.0-SNAPSHOT")
            imports = ET.parse(base / "pom.xml").findall("dependencyManagement/dependencies/dependency")
            self.assertEqual({"framework-dependencies": "2.0-SNAPSHOT",
                              "framework-starter-dependencies": "2.0-SNAPSHOT"},
                             {dep.findtext("artifactId"): dep.findtext("version") for dep in imports})

    def test_detects_transitive_imports_and_invalid_production_scope(self):
        with tempfile.TemporaryDirectory() as directory:
            module = Path(directory)
            jar = module / "example.jar"
            with ZipFile(jar, "w") as archive:
                archive.writestr("example/Api.class", b"")
            report = module / REPORT
            report.parent.mkdir()
            report.write_text(f"  example:library:jar:1:test:{jar} -- module sample\n")
            for source in ("main", "test"):
                root = module / "src" / source / "java"
                root.mkdir(parents=True)
                (root / "Probe.java").write_text("import static example.Api.call;\nimport java.time.Instant;")
            pom = module / "pom.xml"
            pom.write_text("<project/>")
            self.assertEqual((["example:library"], []), check(module, "test"))
            pom.write_text("""<project><dependencies><dependency><groupId>example</groupId>
                <artifactId>library</artifactId><scope>test</scope></dependency></dependencies></project>""")
            self.assertEqual(([], []), check(module, "test"))
            self.assertEqual((["example:library"], []), check(module, "main"))

    def test_release_rejects_snapshot_before_resolving_artifacts(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "pom.xml").write_text("<project><version>1-SNAPSHOT</version></project>")
            with patch("verify_consumers.ROOT", root), self.assertRaisesRegex(ValueError, "Snapshot"):
                verify(root, True)
