"""Verify installed starter artifacts in independent, versionless Maven consumers."""
import argparse
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from check_dependencies import ROOT, artifacts, dependencies, modules, verify_all
from check_error_codes import verify_error_codes

PLUGIN = "org.apache.maven.plugins:maven-dependency-plugin:3.7.0"
PREFIX = "framework-starter-"
IMPORTS = "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports"
CALLS = {
    "audit": "new audit.AuditAutoConfiguration()",
    "audit-actuator": "new audit.actuator.AuditActuatorAutoConfiguration()",
    "autoconfigure": "new autoconfigure.naming.NamespaceAutoConfiguration()"
                     ".namespaceResolver(new org.springframework.core.env.StandardEnvironment())",
    "domain-eventstore": "new domain.eventstore.NoopDomainEventStore()",
    "id-cosid": "new id.cosid.CosIdIdGeneratorAutoConfiguration()",
    "lock-redis": "new lock.redis.RedisLockAutoConfiguration().redisLockProperties().getLeaseTime()",
    "message": "message.converter.SpringMessageConverterFactory.create()",
    "message-rabbitmq": "message.rabbitmq.RabbitMessageAutoConfiguration.class",
    "outbox": 'outbox.error.OutboxError.ENVELOPE_INVALID.getErrorCode().equals("100500")',
    "persistence-jpa": "new persistence.jpa.PersistenceJpaAutoConfiguration().persistenceProperties()",
    "persistence-mybatisplus": "new persistence.mybatisplus.PersistenceMybatisPlusAutoConfiguration().persistenceProperties()",
    "scheduler-xxljob": "new scheduler.xxljob.XxlJobSchedulerAutoConfiguration().xxlJobSchedulerProperties()",
    "webflux": "new webflux.error.WebFluxExceptionHandler().failure(new Exception()).getStatusCode().value() == 500",
    "webmvc": "new webmvc.error.WebMvcExceptionHandler().failure(new Exception()).getStatusCode().value() == 500",
}
# Keep the documented audit classpaths independent of additions to the starter POMs.
AUDIT_COMMON = (("com.fasterxml.jackson.core", "jackson-databind"),
                ("org.springframework.boot", "spring-boot-autoconfigure"),
                ("org.springframework", "spring-context"))
AUDIT_APIS = {
    "audit": AUDIT_COMMON + (("org.springframework", "spring-aop"),
                             ("org.springframework", "spring-expression"),
                             ("org.slf4j", "slf4j-api"),
                             ("io.micrometer", "micrometer-core")),
    "audit-actuator": AUDIT_COMMON + (("org.springframework.boot", "spring-boot-actuator"),),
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
    if name in AUDIT_APIS:
        for group, artifact in AUDIT_APIS[name]:
            deps += dependency(group, artifact)
    else:
        for (group, artifact), scope in dependencies(ROOT / (PREFIX + name)).items():
            if scope == "provided" and artifact not in EXCLUDED:
                deps += dependency(group, artifact)
    if name == "outbox":
        deps += dependency("org.hibernate.validator", "hibernate-validator")
        deps += dependency("org.apache.tomcat.embed", "tomcat-embed-el")
        deps += dependency("com.fasterxml.jackson.datatype", "jackson-datatype-jsr310")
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
    if name == "autoconfigure":
        checks.append(f"""
            var postProcessor = {prefix}autoconfigure.conversion.Jsr310ConversionAutoConfiguration
                    .jsr310ConverterRegistryPostProcessor();
            var registry = new org.springframework.core.convert.support.GenericConversionService();
            postProcessor.postProcessAfterInitialization(registry, "conversions");
            if (!java.time.Instant.EPOCH.equals(registry.convert(new java.util.Date(0), java.time.Instant.class))) {{
                throw new AssertionError("Missing JSR-310 converter");
            }}
        """)
    if name == "persistence-jpa":
        checks.append(f"""
            var naming = new {prefix}persistence.jpa.naming.PersistencePhysicalNamingStrategy("app_", "_d_o");
            var logical = org.hibernate.boot.model.naming.Identifier.toIdentifier("OrderItemDO", true);
            var physical = naming.toPhysicalTableName(logical, null);
            if (!physical.isQuoted() || !"app_order_item".equals(physical.getText())) {{
                throw new AssertionError("Unexpected JPA physical name");
            }}
        """)
    if name == "id-cosid":
        checks.append("""
            var generator = ((com.cloud.framework.starter.id.cosid.CosIdIdGeneratorAutoConfiguration) result)
                    .longIdGenerator(new me.ahoo.cosid.provider.DefaultIdGeneratorProvider());
            try {
                generator.nextId(" ");
                throw new AssertionError("Expected rejection of blank generator name");
            } catch (com.cloud.framework.kernel.error.FrameworkException failure) {
                if (!"100001".equals(failure.getErrorCode())) {
                    throw failure;
                }
            }
        """)
    if name == "lock-redis":
        checks.append("""
            var provider = new com.cloud.framework.starter.lock.redis.springintegration.SpringIntegrationLockProvider(
                    key -> new java.util.concurrent.locks.ReentrantLock(),
                    names -> { throw new AssertionError("Invalid key reached normalization"); });
            try {
                provider.obtain("orders", " ");
                throw new AssertionError("Expected rejection of blank key segment");
            } catch (com.cloud.framework.kernel.error.FrameworkException failure) {
                if (!"100001".equals(failure.getErrorCode())) {
                    throw failure;
                }
            }
        """)
    if name == "domain-eventstore":
        checks.append(f"""
            var store = (com.cloud.framework.domain.DomainEventStore) result;
            com.cloud.framework.domain.DomainEvent event = () -> java.time.Instant.EPOCH;
            store.appendAll(java.util.List.of(event, event));
            store.appendAll(java.util.List.of(event));
            try {{
                store.appendAll(java.util.Arrays.asList(event, null));
                throw new AssertionError("Expected rejection of null domain event");
            }} catch (com.cloud.framework.kernel.error.FrameworkException failure) {{
                if (!"100001".equals(failure.getErrorCode())) {{
                    throw failure;
                }}
            }}
        """)
    if name == "message-rabbitmq":
        checks.append(f"""
            try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext(
                    {prefix}message.rabbitmq.RabbitMessageAutoConfiguration.class)) {{
                if (context.containsBean("defaultMessageConverter")) {{
                    throw new AssertionError("Expected an independent RabbitMQ classpath");
                }}
                context.getBean({prefix}message.rabbitmq.reliability.RabbitPublisherConfirm.class)
                        .send(() -> {{}}, data -> {{ throw new AssertionError("Unexpected confirmation mode"); }});
                var registrar = new org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistrar();
                context.getBean(org.springframework.amqp.rabbit.annotation.RabbitListenerConfigurer.class)
                        .configureRabbitListeners(registrar);
                class Receiver {{
                    public Integer receive(Integer value) {{ return value; }}
                }}
                var handler = registrar.getMessageHandlerMethodFactory().createInvocableHandlerMethod(
                        new Receiver(), Receiver.class.getMethod("receive", Integer.class));
                if (!Integer.valueOf(42).equals(handler.invoke(new org.springframework.messaging.support.GenericMessage<>("42")))) {{
                    throw new AssertionError("Missing default listener payload conversion");
                }}
            }}
            var callback = new {prefix}message.rabbitmq.reliability.LoggingConfirmCallback();
            callback.confirm(null, false, null);
            callback.confirm(null, false, null);
        """)
    if name == "outbox":
        for probe in (ROOT / "framework-starter-tests/src/it/outbox").glob("*.java"):
            (source / probe.name).write_text(probe.read_text())
        checks.append("probe.ReliableOutboxProbe.verify();")
        checks.append(f"""
            var event = new com.cloud.framework.message.integration.DefaultIntegrationEvent<>(
                    "id", "order.created", java.time.Instant.EPOCH, "aggregate", "key", "business");
            var headers = com.cloud.framework.message.integration.IntegrationEventHeaders.from(event);
            if (!"order.created".equals(headers.get("x-event-type")) || headers.size() != 4) {{
                throw new AssertionError();
            }}
            java.util.function.BiFunction<{prefix}outbox.persistence.IntegrationEventOutboxRepository,
                    Integer, java.util.List<String>> pending =
                    {prefix}outbox.persistence.IntegrationEventOutboxRepository::findPendingBatchIds;
        """)
    if name in ("webmvc", "webflux"):
        handler = "WebMvcExceptionHandler" if name == "webmvc" else "WebFluxExceptionHandler"
        checks.append(f"""
            var handler = new {prefix}{name}.error.{handler}();
            com.cloud.framework.kernel.error.FrameworkException failure =
                    com.cloud.framework.kernel.error.FrameworkException.illegalArgument();
            for (int i = 0; i < 2; i++) {{
                org.springframework.http.ResponseEntity<com.cloud.framework.core.response.Result<Void>> response =
                        handler.failure(failure);
                if (response.getStatusCode().value() != 500
                        || !"100001".equals(response.getBody().code())
                        || !"FRAMEWORK: Illegal argument".equals(response.getBody().message())
                        || response.getBody().data() != null) {{
                    throw new AssertionError();
                }}
                response = handler.validationFailure(new jakarta.validation.ConstraintViolationException(
                        "private-" + i, java.util.Set.of()));
                if (response.getStatusCode().value() != 500
                        || !"100000".equals(response.getBody().code())
                        || !"FRAMEWORK: Internal error".equals(response.getBody().message())
                        || response.getBody().data() != null) {{
                    throw new AssertionError("Unattributed validation must be a server error");
                }}
                response = handler.failure(new IllegalStateException("private-" + i));
                if (response.getStatusCode().value() != 500
                        || !"100000".equals(response.getBody().code())
                        || !"FRAMEWORK: Internal error".equals(response.getBody().message())
                        || response.getBody().data() != null) {{
                    throw new AssertionError();
                }}
            }}
        """)
    if name in AUDIT_APIS:
        probe = ROOT / "framework-starter-tests" / "src/it" / name / "AuditProbe.java"
        (source / "AuditProbe.java").write_text(probe.read_text())
        disabled = probe.parent.parent / "DisabledAuditProbe.java"
        (source / disabled.name).write_text(disabled.read_text())
        checks.append("probe.AuditProbe.verify();")
    if name == "persistence-mybatisplus":
        checks.append("""
            var config = new com.cloud.framework.starter.persistence.mybatisplus.PersistenceMybatisPlusAutoConfiguration();
            com.cloud.framework.persistence.PersistenceProperties properties = config.persistenceProperties();
            properties.getNaming().setTablePrefix("app_");
            com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor naming =
                    (com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor)
                            config.dynamicTableNameInnerInterceptor(properties);
            try (java.sql.Connection db = java.sql.DriverManager.getConnection("jdbc:h2:mem:probe");
                 java.sql.Statement statement = db.createStatement()) {
                statement.execute("create table app_orders (id integer primary key)");
                statement.executeUpdate(naming.changeTable("insert into orders_d_o values (42)"));
                properties.getNaming().setTableSuffix("_item_detail");
                try (java.sql.ResultSet rows = statement.executeQuery(
                        naming.changeTable("select id from orders_item_detail"))) {
                    if (!rows.next() || rows.getInt(1) != 42) {
                        throw new AssertionError();
                    }
                }
            }
        """)
    (source / "Probe.java").write_text(f"""public class Probe {{
        public static void main(String[] args) throws Exception {{
            Object result = {expression};
            if (result == null || Boolean.FALSE.equals(result)) {{
                throw new AssertionError();
            }}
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


def check_outbox_classpath(paths):
    excluded = ("mapstruct-", "framework-core-", "framework-starter-message-rabbitmq-",
                "spring-amqp-", "spring-rabbit-", "amqp-client-")
    unexpected = [p.name for p in paths if p.name.startswith(excluded)]
    if unexpected:
        raise ValueError(f"Outbox must run independently of MapStruct, framework-core and RabbitMQ: {unexpected}")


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
    spring_core = dict(artifacts(ROOT / "framework-starter-autoconfigure"))[("org.springframework", "spring-core")]
    verify_error_codes(repo, version, jars, spring_core)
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
            paths = [Path(p) for p in cp.split(os.pathsep)]
            if name == "outbox":
                check_outbox_classpath(paths)
                direct = [str(p) for p in paths if not p.name.startswith(
                    ("jackson-", "spring-tx-", "spring-retry-", "micrometer-core-"))]
                direct_cp = os.pathsep.join([str(target / "classes"), *direct])
                subprocess.run(["java", "-cp", direct_cp, "probe.DirectOutboxProbe"], cwd=target, check=True)
                without_provider = [p for p in direct if not Path(p).name.startswith("hibernate-validator-")]
                missing_cp = os.pathsep.join([str(target / "classes"), *without_provider])
                subprocess.run(["java", "-cp", missing_cp, "probe.DirectOutboxProbe", "no-provider"],
                               cwd=target, check=True)
                cp = os.pathsep.join(str(p) for p in paths if not p.name.startswith("micrometer-core-"))
            if name == "audit" and any(p.name.startswith(("spring-web-", "spring-boot-actuator-", "spring-tx-")) for p in paths):
                raise ValueError("Core audit probe requires a non-Web classpath without Actuator or Spring TX")
            if name in AUDIT_APIS:
                without_jackson = [str(p) for p in paths if not p.name.startswith("jackson-")]
                disabled_cp = os.pathsep.join([str(target / "classes"), *without_jackson])
                subprocess.run(["java", "-cp", disabled_cp, "probe.DisabledAuditProbe"], cwd=target, check=True)
            starters = [path for path in paths if path.name.startswith(PREFIX)]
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
