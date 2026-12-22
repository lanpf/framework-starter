package com.cloud.framework.starter.audit.actuator.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.audit.actuator.AuditActuatorAutoConfiguration;
import com.cloud.framework.starter.audit.actuator.AuditFailureHandoff;
import com.cloud.framework.starter.audit.actuator.AuditFailureHandoff.Failure;
import com.cloud.framework.starter.audit.actuator.AuditPrincipalResolver;
import com.cloud.framework.starter.audit.actuator.AuditValueProtector;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.UnsatisfiedDependencyException;
import org.springframework.boot.actuate.audit.AuditEvent;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

class MethodAuditIT {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private AnnotationConfigApplicationContext start(String actor, Class<?> writer) {
        return start(actor, writer, null);
    }

    private AnnotationConfigApplicationContext start(String actor, Class<?> writer, AuditFailureHandoff handoff) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
        if (handoff != null) {
            context.registerBean(AuditFailureHandoff.class, () -> handoff);
        }
        context.registerBean(AuditPrincipalResolver.class, () -> () -> actor);
        context.registerBean(AuditValueProtector.class, () -> (field, value) -> value.replace("internal-name", "hidden"));
        context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
        context.registerBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
        context.register(AuditActuatorAutoConfiguration.class, Api.class, CheckService.class, writer);
        context.refresh();
        return context;
    }

    private AuditEvent onlyEvent(AnnotationConfigApplicationContext context) {
        List<AuditEvent> events = context.getBean(InMemoryAuditEventRepository.class).find(null, null, null);
        assertEquals(1, events.size());
        return events.get(0);
    }

    @Test
    void shouldFreezeBothSnapshotsAndWriteOnce() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            List<Integer> versions = new ArrayList<>(List.of(1));
            Command cmd = new Command("config", "op-1", versions, "private-test-marker");
            Result<List<Integer>> result = context.getBean(Api.class).publish(cmd);
            assertSame(versions, result.data());
            versions.clear();
            AuditEvent event = onlyEvent(context);
            assertEquals(NOW, event.getTimestamp());
            assertEquals("alice", event.getPrincipal());
            assertEquals("config.publish.SUCCESS", event.getType());
            assertEquals(Map.of("input", Map.of("versions", List.of(1), "token", "***"),
                    "output", Map.of("versions", List.of(1, 2)), "correlationId", "op-1"), event.getData());
            assertThrows(UnsupportedOperationException.class, event.getData()::clear);
        }
    }

    @Test
    void shouldUseResultFailureDefaultsAndOmitAbsentCorrelation() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            Result<?> result = context.getBean(Api.class).publish(new Command("config", null, List.of(), "hidden"));
            assertFalse(result.isSuccess());
            AuditEvent event = onlyEvent(context);
            assertEquals("config.publish.FAILURE", event.getType());
            assertFalse(event.getData().containsKey("correlationId"));
            assertEquals(Map.of("errorCode", "42", "errorMessage", "invalid"), event.getData().get("output"));
        }
    }

    @Test
    void shouldNormalizeExceptionsWithoutEvaluatingReturnExpressions() {
        for (RuntimeException failure : List.of(FrameworkException.illegalState("private-test-marker"),
                new IllegalArgumentException("private-test-marker"))) {
            try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
                Api api = context.getBean(Api.class);
                assertSame(failure, assertThrows(RuntimeException.class, () -> api.fail(failure)));
                AuditEvent event = onlyEvent(context);
                assertEquals("config.change.FAILURE", event.getType());
                FrameworkError error = failure instanceof FrameworkException
                        ? FrameworkError.ILLEGAL_STATE : FrameworkError.INTERNAL_ERROR;
                assertEquals(Map.of("errorCode", error.getErrorCode(), "errorMessage", error.getErrorMessage()),
                        event.getData().get("output"));
            }
        }
    }

    @Test
    void shouldRejectUntrustedActorBeforeInvocation() {
        try (AnnotationConfigApplicationContext context = start(" ", InMemoryAuditEventRepository.class)) {
            List<Integer> versions = new ArrayList<>(List.of(1));
            assertThrows(FrameworkException.class, () -> context.getBean(Api.class)
                    .publish(new Command("config", null, versions, null)));
            assertEquals(List.of(1), versions);
            assertTrue(context.getBean(InMemoryAuditEventRepository.class).find(null, null, null).isEmpty());
        }
    }

    @Test
    void shouldPreserveOutcomeAndReportCompletionAndWriteFailuresSeparately() {
        Logger logger = (Logger) LoggerFactory.getLogger("com.cloud.framework.starter.audit.actuator");
        ListAppender<ILoggingEvent> output = new ListAppender<>();
        output.start();
        logger.addAppender(output);
        try (AnnotationConfigApplicationContext context = start("alice", BrokenWriter.class)) {
            Api api = context.getBean(Api.class);
            RuntimeException failure = new IllegalArgumentException("original");
            assertEquals("ok", api.invalidOutput());
            assertSame(failure, assertThrows(RuntimeException.class, () -> api.fail(failure)));
            assertTrue(api.publish(new Command("config", null, new ArrayList<>(List.of(1)), null)).isSuccess());
            SimpleMeterRegistry meters = context.getBean(SimpleMeterRegistry.class);
            assertEquals(1, meters.get("framework.audit.failures").tag("stage", "completion").counter().count());
            assertEquals(2, meters.get("framework.audit.failures").tag("stage", "write").counter().count());
        } finally {
            logger.detachAppender(output);
            output.stop();
        }
        assertEquals(2, output.list.size());
        assertTrue(output.list.stream().allMatch(event -> event.getFormattedMessage().contains("windowMs=")));
        assertTrue(output.list.stream().anyMatch(event -> event.getFormattedMessage().contains("stage=completion")));
        assertTrue(output.list.stream().anyMatch(event -> event.getFormattedMessage().contains("stage=write")));
        assertTrue(output.list.stream().noneMatch(event -> event.getThrowableProxy() != null
                || event.getFormattedMessage().contains("private-test-marker")));
    }

    @Test
    void shouldRequireTrustedResolverAndAWriterWhenEnabled() {
        for (boolean registerActor : List.of(true, false)) {
            try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
                context.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
                if (registerActor) {
                    context.registerBean(AuditPrincipalResolver.class, () -> () -> "alice");
                } else {
                    context.register(InMemoryAuditEventRepository.class);
                }
                context.register(AuditActuatorAutoConfiguration.class, Api.class);
                assertThrows(UnsatisfiedDependencyException.class, context::refresh);
            }
        }
    }

    @Test
    void shouldAuditInterfaceDeclarationAndHonorCustomFailureRule() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            assertEquals("rejected", context.getBean(Contract.class).check());
            AuditEvent event = onlyEvent(context);
            assertEquals("config.check.FAILURE", event.getType());
            assertEquals(Map.of("reason", "rejected"), event.getData().get("output"));
        }
    }

    interface Contract {
        @Audit(resourceType = "config", action = "check", returnFailureWhen = "#root == 'rejected'",
                onReturnFailure = @Audit.Field(name = "reason", value = "#root"))
        String check();
    }

    static class CheckService implements Contract {
        @Override
        public String check() {
            return "rejected";
        }
    }

    @Test
    void shouldProtectActorTemplatesCorrelationAndFailureText() {
        try (AnnotationConfigApplicationContext context = start("13800001234", InMemoryAuditEventRepository.class)) {
            Api api = context.getBean(Api.class);
            assertEquals("email private@example.org", api.reject("internal-name", "13800001234").message());
            AuditEvent event = onlyEvent(context);
            assertEquals("138****1234", event.getPrincipal());
            assertEquals("hidden.138****1234.FAILURE", event.getType());
            assertEquals("138****1234", event.getData().get("correlationId"));
            assertEquals(Map.of("note", "hidden"), event.getData().get("input"));
            assertEquals(Map.of("errorCode", "42", "errorMessage", "email ***@***"), event.getData().get("output"));
        }
    }

    @Test
    void shouldCommitProtectedHandoffIndependentlyAndDeduplicateByDeliveryId() throws Exception {
        JdbcDataSource database = new JdbcDataSource();
        database.setURL("jdbc:h2:mem:method_audit");
        try (java.sql.Connection anchor = database.getConnection()) {
            JdbcTemplate jdbc = new JdbcTemplate(database);
            jdbc.execute("create table operations (id int primary key)");
            jdbc.execute("create table audit_repair (id varchar(36) primary key, details clob not null)");
            DataSourceTransactionManager transactions = new DataSourceTransactionManager(database);
            TransactionTemplate independent = new TransactionTemplate(transactions);
            independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            List<Failure> handed = new ArrayList<>();
            AuditFailureHandoff handoff = failure -> {
                String details;
                try {
                    details = new ObjectMapper().writeValueAsString(failure.payload());
                } catch (IOException invalid) {
                    throw new IllegalStateException(invalid);
                }
                independent.executeWithoutResult(status ->
                        jdbc.update("merge into audit_repair key(id) values (?, ?)", failure.deliveryId(), details));
                handed.add(failure);
            };
            try (AnnotationConfigApplicationContext context = start("13800001234", BrokenWriter.class, handoff)) {
                List<Integer> versions = new ArrayList<>(List.of(1));
                new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                    jdbc.update("insert into operations values (1)");
                    assertTrue(context.getBean(Api.class)
                            .publish(new Command("config", "op", versions, "private-test-marker")).isSuccess());
                    tx.setRollbackOnly();
                });
                assertEquals(List.of(1, 2), versions);
                versions.clear();
                assertEquals(1, handed.size());
                Failure failure = handed.get(0);
                assertEquals(AuditFailureHandoff.Stage.WRITE, failure.stage());
                assertEquals(NOW, failure.timestamp());
                assertEquals("138****1234", failure.principal());
                assertEquals(AuditRecord.Outcome.SUCCESS, failure.outcome());
                assertSame(context.getBean(BrokenWriter.class).attempt.getPayload(), failure.payload());
                assertEquals(failure.deliveryId(), failure.payload().get(AuditFailureHandoff.DELIVERY_ID));
                assertEquals(Map.of("versions", List.of(1), "token", "***"), failure.payload().get("input"));
                assertEquals(Map.of("versions", List.of(1, 2)), failure.payload().get("output"));
                assertThrows(UnsupportedOperationException.class, failure.payload()::clear);
                assertEquals(0, jdbc.queryForObject("select count(*) from operations", Integer.class));
                assertEquals(1, jdbc.queryForObject("select count(*) from audit_repair", Integer.class));
                handoff.accept(failure);
                String saved = jdbc.queryForObject("select details from audit_repair", String.class);
                assertTrue(saved.contains(failure.deliveryId()));
                assertFalse(saved.contains("private-test-marker"));
            }
        }
    }

    @Test
    void shouldDistinguishMissingOutputFromAnUnknownOutcomeAndNeverReplayTheBusinessCall() {
        List<Failure> entries = new ArrayList<>();
        try (AnnotationConfigApplicationContext context = start("alice", BrokenWriter.class, entries::add)) {
            Api api = context.getBean(Api.class);
            assertEquals("ok", api.invalidOutput());
            assertEquals("ok", api.invalidCondition());
            RuntimeException original = new IllegalArgumentException("private-test-marker");
            assertSame(original, assertThrows(RuntimeException.class, () -> api.fail(original)));
            assertEquals(3, entries.size());
            assertEquals(3, entries.stream().map(Failure::deliveryId).distinct().count());
            assertEquals(AuditFailureHandoff.Stage.COMPLETION, entries.get(0).stage());
            assertEquals(AuditRecord.Outcome.SUCCESS, entries.get(0).outcome());
            assertFalse(entries.get(0).payload().containsKey("output"));
            assertEquals(AuditFailureHandoff.Stage.COMPLETION, entries.get(1).stage());
            assertNull(entries.get(1).outcome());
            assertEquals(AuditRecord.Outcome.FAILURE, entries.get(2).outcome());
            assertFalse(entries.get(2).payload().toString().contains("private-test-marker"));
        }
    }

    @Test
    void shouldKeepBusinessOutcomeWhenBothAuditChannelsFail() {
        try (AnnotationConfigApplicationContext context = start("alice", BrokenWriter.class, failure -> {
            throw new IllegalStateException("private-test-marker");
        })) {
            Api api = context.getBean(Api.class);
            RuntimeException original = new IllegalArgumentException("original");
            assertSame(original, assertThrows(RuntimeException.class, () -> api.fail(original)));
            assertEquals("ok", api.invalidOutput());
            SimpleMeterRegistry meters = context.getBean(SimpleMeterRegistry.class);
            assertEquals(2, meters.get("framework.audit.failures").tag("stage", "handoff").counter().count());
        }
    }

    @Test
    void shouldSupportMigratedResultFieldsWithoutHandingOffConfirmedWrites() {
        List<Failure> entries = new ArrayList<>();
        try (AnnotationConfigApplicationContext context =
                     start("alice", InMemoryAuditEventRepository.class, entries::add)) {
            Api api = context.getBean(Api.class);
            assertTrue(api.publishDraft(new DraftRequest("rev-1")).isSuccess());
            AuditEvent event = onlyEvent(context);
            assertEquals("INGRESS_DRAFT.gateway.draft.publish.SUCCESS", event.getType());
            assertEquals(Map.of("revision", "rev-1"), event.getData().get("input"));
            assertEquals(Map.of("outcome", "PUBLISHED", "snapshotVersion", "v2"), event.getData().get("output"));
            assertTrue(event.getData().containsKey(AuditFailureHandoff.DELIVERY_ID));
            assertTrue(entries.isEmpty());
        }
    }

    @Test
    void shouldRejectMissingRequiredHandoffAtStartup() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                    Map.of("framework.audit.enabled", true, "framework.audit.handoff-required", true)));
            context.registerBean(AuditPrincipalResolver.class, () -> () -> "alice");
            context.register(AuditActuatorAutoConfiguration.class, InMemoryAuditEventRepository.class);
            BeanCreationException failure = assertThrows(BeanCreationException.class, context::refresh);
            assertTrue(failure.getMessage().contains("AuditFailureHandoff"));
        }
    }

    @Test
    void shouldNotSwallowFatalWriterErrors() {
        try (AnnotationConfigApplicationContext context = start("alice", FatalWriter.class)) {
            assertThrows(LinkageError.class, () -> context.getBean(Contract.class).check());
        }
    }

    static class FatalWriter implements AuditRecorder<AuditRecord> {
        @Override
        public void record(AuditRecord record) {
            throw new LinkageError("test");
        }
    }

    static class BrokenWriter implements AuditRecorder<AuditRecord> {
        private AuditRecord attempt;

        @Override
        public void record(AuditRecord record) {
            attempt = record;
            throw new IllegalStateException("private-test-marker");
        }
    }

    public record Command(String resource, String id, List<Integer> versions, String token) {}

    public record DraftRequest(String expectedSourceRevision) {}
    public record Publication(String outcome, String snapshotVersion) {}

    @RestController
    public static class Api {
        @PostMapping(name = "gateway.draft.publish")
        @Audit(resourceType = "INGRESS_DRAFT",
                input = @Audit.Field(name = "revision", value = "#request.expectedSourceRevision"),
                onReturnSuccess = {@Audit.Field(name = "outcome", value = "data.outcome"),
                        @Audit.Field(name = "snapshotVersion", value = "data.snapshotVersion")})
        public Result<Publication> publishDraft(DraftRequest request) {
            return Result.success(new Publication("PUBLISHED", "v2"));
        }

        @Audit(resourceType = "#{#name}", action = "#{#identifier}", correlationId = "#identifier",
                input = @Audit.Field(name = "note", value = "#name"))
        public Result<Void> reject(String name, String identifier) {
            return Result.failure("42", "email private@example.org");
        }

        @PostMapping(name = "publish")
        @Audit(resourceType = "#{#cmd.resource}", correlationId = "#cmd.id",
                input = {@Audit.Field(name = "versions", value = "#cmd.versions"),
                        @Audit.Field(name = "token", value = "#cmd.token")},
                onReturnSuccess = @Audit.Field(name = "versions", value = "data"))
        public Result<List<Integer>> publish(Command cmd) {
            if (cmd.versions().isEmpty()) {
                return Result.failure("42", "invalid");
            }
            cmd.versions().add(2);
            return Result.success(cmd.versions());
        }

        @Audit(resourceType = "config", action = "change", returnFailureWhen = "missing")
        public void fail(RuntimeException failure) {
            throw failure;
        }

        @Audit(resourceType = "config", action = "change", returnFailureWhen = "missing")
        public String invalidCondition() {
            return "ok";
        }

        @Audit(resourceType = "config", action = "change", onReturnSuccess = @Audit.Field(name = "x", value = "missing"))
        public String invalidOutput() {
            return "ok";
        }
    }
}
