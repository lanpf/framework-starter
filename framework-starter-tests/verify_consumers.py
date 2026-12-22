"""Verify installed starter artifacts in independent, versionless Maven consumers."""
import argparse
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from check_dependencies import ROOT, artifacts, dependencies, modules, verify_all

PLUGIN = "org.apache.maven.plugins:maven-dependency-plugin:3.7.0"
PREFIX = "framework-starter-"
IMPORTS = "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports"
CALLS = {
    "audit-actuator": "new audit.actuator.AuditActuatorAutoConfiguration()",
    "autoconfigure": "new autoconfigure.naming.NamespaceAutoConfiguration()"
                     ".namespaceResolver(new org.springframework.core.env.StandardEnvironment())",
    "domain-eventstore": 'domain.eventstore.error.DomainEventStoreError.SERIALIZATION_FAILED.getErrorCode().equals("100520")',
    "id-cosid": "new id.cosid.CosIdIdGeneratorAutoConfiguration()",
    "lock-redis": "new lock.redis.RedisLockAutoConfiguration().redisLockProperties().getLeaseTime()",
    "message": "message.converter.SpringMessageConverterFactory.create()",
    "message-rabbitmq": "new message.rabbitmq.RabbitMessageAutoConfiguration()"
                        ".rabbitPublisherConfirm(new com.cloud.framework.starter.message.rabbitmq.RabbitMessageProperties())",
    "outbox": 'outbox.error.OutboxError.STATE_UPDATE_FAILED.getErrorCode().equals("100503")',
    "persistence-jpa": "new persistence.jpa.PersistenceJpaAutoConfiguration().persistenceProperties()",
    "persistence-mybatisplus": "new persistence.mybatisplus.PersistenceMybatisPlusAutoConfiguration().persistenceProperties()",
    "scheduler-xxljob": "new scheduler.xxljob.XxlJobSchedulerAutoConfiguration().xxlJobSchedulerProperties()",
    "webflux": "new webflux.error.WebFluxExceptionHandler().failure(new Exception()).getStatusCode().value() == 500",
    "webmvc": "new webmvc.error.WebMvcExceptionHandler().failure(new Exception()).getStatusCode().value() == 500",
}
# Build-time processors and capabilities not selected by the smoke applications.
EXCLUDED = {"lombok", "lombok-mapstruct-binding", "mapstruct-processor", "guava",
            "redisson", "redisson-spring-boot-starter"}
PARENT = "<groupId>check</groupId><artifactId>consumers</artifactId><version>1</version>"
HEADER = "<project><modelVersion>4.0.0</modelVersion>"


def dependency(group, artifact, version=None):
    imported = f"<version>{version}</version><type>pom</type><scope>import</scope>" if version else ""
    return (f"<dependency><groupId>{group}</groupId><artifactId>{artifact}</artifactId>"
            f"{imported}</dependency>")


def create_project(base, version):
    boms = (dependency("com.cloud", "framework-dependencies", version)
            + dependency("com.cloud", "framework-starter-dependencies", version))
    children = "".join(f"<module>{name}</module>" for name in CALLS)
    (base / "pom.xml").write_text(f"""{HEADER}{PARENT}<packaging>pom</packaging>
        <dependencyManagement><dependencies>{boms}</dependencies></dependencyManagement>
        <build><plugins><plugin><artifactId>maven-compiler-plugin</artifactId><version>3.14.1</version>
        <configuration><release>17</release></configuration></plugin></plugins></build>
        <modules>{children}</modules></project>""")


def create_consumer(base, name, jar):
    module = base / name
    source = module / "src/main/java"
    source.mkdir(parents=True)
    deps = dependency("com.cloud", PREFIX + name)
    for (group, artifact), scope in dependencies(ROOT / (PREFIX + name)).items():
        if scope != "provided" or artifact in EXCLUDED or (name == "audit-actuator" and artifact == "spring-web"):
            continue
        deps += dependency(group, artifact)
    if name == "webmvc":
        deps += dependency("jakarta.servlet", "jakarta.servlet-api")
    if name == "persistence-mybatisplus":
        deps += dependency("com.h2database", "h2")
    (module / "pom.xml").write_text(f"{HEADER}<parent>{PARENT}</parent><artifactId>{name}</artifactId>"
                                    f"<dependencies>{deps}</dependencies></project>")
    with ZipFile(jar) as archive:
        configs = archive.read(IMPORTS).decode().splitlines()
    checks = [f'Class.forName("{c}").getDeclaredMethods();' for c in configs if c and not c.startswith("#")]
    if not checks:
        raise ValueError(f"Empty auto-configuration list in {jar}")
    call = CALLS[name]
    prefix = "com.cloud.framework.starter."
    expression = call.replace("new ", "new " + prefix, 1) if call.startswith("new ") else prefix + call
    if name == "persistence-mybatisplus":
        checks.append("""
            var config = new com.cloud.framework.starter.persistence.mybatisplus.PersistenceMybatisPlusAutoConfiguration();
            var properties = config.persistenceProperties();
            properties.getNaming().setTablePrefix("app_");
            var naming = (com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor)
                    config.dynamicTableNameInnerInterceptor(properties);
            try (java.sql.Connection db = java.sql.DriverManager.getConnection("jdbc:h2:mem:probe");
                 java.sql.Statement statement = db.createStatement()) {
                statement.execute("create table app_orders (id integer primary key)");
                statement.executeUpdate(naming.changeTable("insert into orders_d_o values (42)"));
                properties.getNaming().setTableSuffix("_item_detail");
                try (java.sql.ResultSet rows = statement.executeQuery(
                        naming.changeTable("select id from orders_item_detail"))) {
                    if (!rows.next() || rows.getInt(1) != 42) throw new AssertionError();
                }
            }
        """)
    (source / "Probe.java").write_text(f"""public class Probe {{
        public static void main(String[] args) throws Exception {{
            Object result = {expression};
            if (result == null || Boolean.FALSE.equals(result)) throw new AssertionError();
            {os.linesep.join(checks)}
        }}
    }}""")


def installed(repo, project, version):
    expected = {PREFIX + name for name in CALLS}
    reactor = {m.text for m in project.findall("{*}modules/{*}module")
               if (ROOT / m.text / "src/main/java").is_dir()}
    cloud = repo / "com/cloud"
    bom = cloud / "framework-starter-bom" / version / f"framework-starter-bom-{version}.pom"
    managed = {(d.findtext("{*}groupId"), d.findtext("{*}artifactId"))
               for d in ET.parse(bom).findall("{*}dependencyManagement/{*}dependencies/{*}dependency")}
    jars = {jar.parents[1].name: jar for jar in cloud.glob(f"{PREFIX}*/{version}/*-{version}.jar")}
    if reactor != expected or managed != {("com.cloud", a) for a in expected} or jars.keys() != expected:
        raise ValueError(f"Starter coverage mismatch: {reactor}, {managed}, {jars.keys()}")
    tests = ROOT / "framework-starter-tests"
    for test in [tests, *(pom.parent for pom in tests.glob("*/pom.xml"))]:
        if (cloud / test.name / version).exists():
            raise ValueError(f"Installed test module: {test}")
    return jars


def verify(repo, release):
    project = ET.parse(ROOT / "pom.xml")
    version = project.findtext("{*}version")
    if release:
        for pom in [ROOT / "pom.xml", *ROOT.glob("framework-starter-*/pom.xml")]:
            if "SNAPSHOT" in "".join(ET.parse(pom).getroot().itertext()):
                raise ValueError(f"Snapshot project or BOM version in {pom}")
    jars = installed(repo, project, version)
    mvn = ["mvn", "-q", f"-Dmaven.repo.local={repo}"]
    subprocess.run([*mvn, "-Pintegration-tests", PLUGIN + ":list", "-DoutputAbsoluteArtifactFilename=true",
                    "-DoutputFile=target/verification-dependencies.txt"], cwd=ROOT, check=True)
    verify_all()
    for module in modules():
        if release and any("SNAPSHOT" in path.name for _, path in artifacts(module)):
            raise ValueError(f"Snapshot dependency in {module}")
    with TemporaryDirectory(prefix="starter-consumers-") as temp:
        base = Path(temp)
        create_project(base, version)
        for name in CALLS:
            create_consumer(base, name, jars[PREFIX + name])
        subprocess.run([*mvn, "compile", PLUGIN + ":build-classpath", "-Dmdep.outputFile=target/cp"],
                       cwd=base, check=True)
        for name in CALLS:
            target = base / name / "target"
            cp = (target / "cp").read_text().strip()
            starters = [Path(p) for p in cp.split(os.pathsep) if Path(p).name.startswith(PREFIX)]
            if starters != [jars[PREFIX + name]]:
                raise ValueError(f"Unexpected starter classpath for {name}: {starters}")
            subprocess.run(["java", "-cp", str(target / "classes") + os.pathsep + cp, "Probe"],
                           cwd=target, check=True)
            print(name, "OK", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repository", type=Path, help="Isolated repository used for clean install")
    parser.add_argument("--release", action="store_true", help="Reject snapshot versions")
    args = parser.parse_args()
    verify(args.repository.resolve(), args.release)
