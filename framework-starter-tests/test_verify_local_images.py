"""Offline regression tests for the local image workflow."""
from pathlib import Path
from subprocess import CalledProcessError
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

import verify_local_images as workflow


class ImageSelectionTest(TestCase):
    def test_prefers_pinned_image_even_when_newer_available(self):
        pin = "redis:8.2.1"
        self.assertEqual(pin, workflow.choose_image("redis", pin, ["redis:8.3.1", pin], lambda _: True))

    def test_orders_releases_numerically_and_checks_variant_and_platform(self):
        tags = ["rabbitmq:4.9.8-management", "rabbitmq:4.10.0-management",
                "rabbitmq:4.11.0-management", "rabbitmq:5.0.0", "rabbitmq:latest",
                "rabbitmq:5.0.0-rc.1-management", "other/rabbitmq:6.0.0-management"]
        selected = workflow.choose_image("rabbitmq", "rabbitmq:4.8.1-management", tags,
                                         lambda tag: tag != "rabbitmq:4.11.0-management")
        self.assertEqual("rabbitmq:4.10.0-management", selected)

    def test_pulls_only_missing_service_and_keeps_pins_on_build_failure(self):
        with TemporaryDirectory() as directory:
            pom = Path(directory) / "pom.xml"
            original = workflow.POM.read_text()
            pom.write_text(original)
            with patch.object(workflow, "POM", pom), patch.object(workflow, "docker") as docker, \
                    patch.object(workflow.subprocess, "run") as run, patch("builtins.print"):
                docker.side_effect = ["linux/arm64", "redis:7.2.1\nredis:latest", "linux/arm64"]
                run.side_effect = [None, CalledProcessError(1, "mvn")]
                with self.assertRaises(CalledProcessError):
                    workflow.main()
                pull, build = (call.args[0] for call in run.call_args_list)
                self.assertEqual(["docker", "pull", "--platform", "linux/arm64"], pull[:-1])
                self.assertIn(f"<test.rabbitmq.image>{pull[-1]}</test.rabbitmq.image>", original)
                self.assertIn("-Dtest.redis.image=redis:7.2.1", build)
                self.assertEqual(original, pom.read_text())

    def test_preserves_concurrent_edits_when_verification_finishes(self):
        with TemporaryDirectory() as directory:
            pom = Path(directory) / "pom.xml"
            original = workflow.POM.read_text()
            pom.write_text(original)
            changed = original + "<!-- concurrent edit -->"
            with patch.object(workflow, "POM", pom), patch.object(workflow, "docker") as docker, \
                    patch.object(workflow.subprocess, "run") as run, patch("builtins.print"), \
                    patch.object(workflow, "check_reports"):
                docker.side_effect = ["linux/arm64", "rabbitmq:3.13.1-management\nredis:7.2.1",
                                      "linux/arm64", "linux/arm64"]
                run.side_effect = lambda *args, **kwargs: pom.write_text(changed)
                with self.assertRaisesRegex(RuntimeError, "POM changed"):
                    workflow.main()
                run.assert_called_once()
                self.assertEqual("mvn", run.call_args.args[0][0])
                self.assertEqual(changed, pom.read_text())

    def test_rejects_skipped_or_mismatched_reports(self):
        with TemporaryDirectory() as directory, patch.object(workflow, "TESTS", Path(directory)):
            module = Path(directory) / "sample"
            source = module / "src/test/java/SampleIT.java"
            source.parent.mkdir(parents=True)
            source.write_text('System.getProperty("test.redis.image")')
            report = module / "target/failsafe-reports/TEST-example.SampleIT.xml"
            report.parent.mkdir(parents=True)
            for skipped, tag in [(1, "redis:7.2.1"), (0, "redis:8.0.1")]:
                report.write_text(f'<testsuite tests="1" skipped="{skipped}" failures="0" errors="0">'
                                  f'<properties><property name="test.redis.image" value="{tag}"/>'
                                  '</properties></testsuite>')
                with self.assertRaises(RuntimeError):
                    workflow.check_reports({"test.redis.image": "redis:7.2.1"})
