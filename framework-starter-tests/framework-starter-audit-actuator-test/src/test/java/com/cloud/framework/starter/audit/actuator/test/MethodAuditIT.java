package com.cloud.framework.starter.audit.actuator.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.audit.AuditAutoConfiguration;
import com.cloud.framework.starter.audit.actuator.AuditActuatorAutoConfiguration;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.actuate.audit.AuditEvent;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

class MethodAuditIT {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private AnnotationConfigApplicationContext start(String actor, Class<?> writer) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
        context.registerBean(AuditPrincipalResolver.class, () -> (method, target, arguments) -> actor);
        context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
        context.registerBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
        context.register(AuditAutoConfiguration.class, AuditActuatorAutoConfiguration.class, Api.class,
                CheckService.class, writer);
        context.refresh();
        return context;
    }

    @Test
    void shouldAllowActuatorRecorderWithoutMethodInterception() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
            context.register(InMemoryAuditEventRepository.class, AuditActuatorAutoConfiguration.class);
            context.refresh();
            assertEquals(1, context.getBeansOfType(AuditRecorder.class).size());
            assertTrue(context.getBeansOfType(AuditAutoConfiguration.class).isEmpty());
        }
    }

    private AuditEvent onlyEvent(AnnotationConfigApplicationContext context) {
        List<AuditEvent> events = context.getBean(InMemoryAuditEventRepository.class).find(null, null, null);
        assertEquals(1, events.size());
        return events.get(0);
    }

    private double failures(AnnotationConfigApplicationContext context, String stage) {
        return context.getBean(SimpleMeterRegistry.class)
                .get("framework.audit.failures").tag("stage", stage).counter().count();
    }

    @Test
    void shouldRecordDeclaredValuesAndWriteOnce() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            List<Integer> versions = new ArrayList<>(List.of(1));
            Command cmd = new Command("config", "op-1", versions, "private-test-marker");
            Result<List<Integer>> result = context.getBean(Api.class).publish(cmd);
            assertEquals(List.of(1, 2), result.data());
            assertEquals(List.of(1), versions);
            AuditEvent event = onlyEvent(context);
            assertEquals(NOW, event.getTimestamp());
            assertEquals("alice", event.getPrincipal());
            assertEquals("config.publish.SUCCESS", event.getType());
            assertEquals(Map.of("input", Map.of("versions", List.of(1), "token", "private-test-marker"),
                    "output", Map.of("versions", List.of(1, 2)), "correlationId", "op-1"), event.getData());
            assertThrows(UnsupportedOperationException.class, event.getData()::clear);
        }
    }

    @Test
    void shouldConvertScalarCorrelationIdToString() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            assertEquals("ok", context.getBean(Api.class).numeric(42L));
            AuditEvent event = onlyEvent(context);
            assertEquals("config.numeric.SUCCESS", event.getType());
            assertEquals("42", event.getData().get("correlationId"));
        }
    }

    @Test
    void shouldKeepSeparateSnapshotsWhenInputChangesDuringInvocation() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            List<Integer> versions = new ArrayList<>(List.of(1));
            List<Integer> result = context.getBean(Api.class).mutate(new Command("config", "op-1", versions, null));
            assertSame(versions, result);
            result.add(3);
            AuditEvent event = onlyEvent(context);
            assertEquals(Map.of("versions", List.of(1)), event.getData().get("input"));
            assertEquals(Map.of("versions", List.of(1, 2)), event.getData().get("output"));
        }
    }

    @Test
    void shouldUseOriginalInputWhenMutationPrecedesException() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            Command cmd = new Command("config", null, new ArrayList<>(List.of(1)), null);
            assertThrows(IllegalArgumentException.class, () -> context.getBean(Api.class).mutate(cmd));
            assertEquals(List.of(1, 2), cmd.versions());
            AuditEvent event = onlyEvent(context);
            assertEquals("config.mutate.FAILURE", event.getType());
            assertEquals(Map.of("versions", List.of(1)), event.getData().get("input"));
        }
    }

    @Test
    void shouldKeepBusinessResultOnOutputSerializationFailure() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            List<Object> cyclic = new ArrayList<>();
            cyclic.add(cyclic);
            assertSame(cyclic, context.getBean(Api.class).echo(cyclic));
            assertTrue(context.getBean(InMemoryAuditEventRepository.class).find(null, null, null).isEmpty());
            assertEquals(1.0, failures(context, "after_invoke"));
        }
    }

    @Test
    void shouldRequireMapperForDefaultImplementations() {
        for (Class<?> config : List.of(AuditAutoConfiguration.class, AuditActuatorAutoConfiguration.class)) {
            try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
                context.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
                context.registerBean(AuditPrincipalResolver.class, () -> (method, target, arguments) -> "alice");
                context.registerBean(Clock.class, Clock::systemUTC);
                context.register(config, InMemoryAuditEventRepository.class);
                if (config == AuditAutoConfiguration.class) {
                    context.register(BrokenWriter.class);
                }
                BeanCreationException failure = assertThrows(BeanCreationException.class, context::refresh);
                assertTrue(failure.getMessage().contains("ObjectMapper"), failure::getMessage);
            }
        }
    }

    private record Entry(AuditPolicy getPolicy, String getPrincipal, Instant getTimestamp,
                         String getResourceType, String getAction, AuditRecord.Outcome getOutcome,
                         String getCorrelationId, String getInput, String getOutput) implements AuditRecord {
        Entry(String input, String output) {
            this(AuditPolicy.BEST_EFFORT, "alice", NOW, "config", "read", Outcome.SUCCESS, null, input, output);
        }
    }

    @Test
    void shouldValidateExternalMetadataBeforeParsingSnapshotsOrWriting() {
        InMemoryAuditEventRepository repository = new InMemoryAuditEventRepository();
        var writer = new com.cloud.framework.starter.audit.actuator.recorder.ActuatorAuditRecorder(
                repository, new ObjectMapper());
        var policy = AuditPolicy.BEST_EFFORT;
        var success = AuditRecord.Outcome.SUCCESS;
        for (AuditRecord invalid : new AuditRecord[] {
                null,
                new Entry(null, "alice", NOW, "config", "read", success, null, "{}", "{}"),
                new Entry(policy, null, NOW, "config", "read", success, null, "{}", "{}"),
                new Entry(policy, " ", NOW, "config", "read", success, null, "{", "{}"),
                new Entry(policy, "alice", null, "config", "read", success, null, "{}", "{}"),
                new Entry(policy, "alice", NOW, null, "read", success, null, "{}", "{}"),
                new Entry(policy, "alice", NOW, " ", "read", success, null, "{}", "{}"),
                new Entry(policy, "alice", NOW, "config", null, success, null, "{}", "{}"),
                new Entry(policy, "alice", NOW, "config", " ", success, null, "{}", "{}"),
                new Entry(policy, "alice", NOW, "config", "read", null, null, "{}", "{}")}) {
            FrameworkException failure = assertThrows(FrameworkException.class, () -> writer.record(invalid));
            assertEquals(FrameworkError.ILLEGAL_ARGUMENT.errorCode(), failure.getErrorCode());
        }
        assertTrue(repository.find(null, null, null).isEmpty());
        writer.record(new Entry(policy, "alice", NOW, "config", "read", success, " ", "{}", "{}"));
        assertFalse(repository.find(null, null, null).get(0).getData().containsKey("correlationId"));
    }

    @Test
    void shouldRejectMalformedSnapshotsBeforeWriting() {
        InMemoryAuditEventRepository repository = new InMemoryAuditEventRepository();
        AuditRecorder<AuditRecord> writer = new com.cloud.framework.starter.audit.actuator.recorder.ActuatorAuditRecorder(
                repository, new ObjectMapper());
        for (String value : new String[] {null, "null", "1", "[]", "{", "{} {}"}) {
            FrameworkException failure = assertThrows(FrameworkException.class,
                    () -> writer.record(new Entry("{}", value)));
            assertEquals(FrameworkError.DESERIALIZATION_FAILED.errorCode(), failure.getErrorCode());
        }
        assertTrue(repository.find(null, null, null).isEmpty());
        writer.record(new Entry("{}", "{\"amount\":1234567890.123456789}"));
        assertEquals(Map.of("amount", new java.math.BigDecimal("1234567890.123456789")),
                repository.find(null, null, null).get(0).getData().get("output"));
    }

    @Test
    void shouldSkipAuditWhenInputEvaluationOrSerializationFails() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            Api api = context.getBean(Api.class);
            assertEquals("ok", api.inputExpressionFails(new Command("config", "op-1", new ArrayList<>(List.of(1)), null)));
            List<Object> cyclic = new ArrayList<>();
            cyclic.add(cyclic);
            assertEquals("ok", api.nested(cyclic));
            assertTrue(context.getBean(InMemoryAuditEventRepository.class).find(null, null, null).isEmpty());
            assertEquals(2.0, failures(context, "before_invoke"));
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
    void shouldDegradeOnMissingAuditPrincipal() {
        try (AnnotationConfigApplicationContext context = start(" ", InMemoryAuditEventRepository.class)) {
            List<Integer> versions = new ArrayList<>(List.of(1));
            assertEquals(List.of(1, 2), context.getBean(Api.class)
                    .publish(new Command("config", null, versions, null)).data());
            assertEquals(1.0, failures(context, "before_invoke"));
            assertEquals(List.of(1), versions);
            assertTrue(context.getBean(InMemoryAuditEventRepository.class).find(null, null, null).isEmpty());
        }
    }

    @Test
    void shouldDegradeOnInvalidDynamicResource() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            List<Integer> versions = new ArrayList<>(List.of(1));
            assertEquals(List.of(1, 2), context.getBean(Api.class)
                    .publish(new Command(" ", null, versions, null)).data());
            assertEquals(1.0, failures(context, "before_invoke"));
            assertEquals(List.of(1), versions);
            assertTrue(context.getBean(InMemoryAuditEventRepository.class).find(null, null, null).isEmpty());
        }
    }

    @Test
    void shouldDropRecordWhenConditionOrOutputExtractionFails() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            Api api = context.getBean(Api.class);
            assertEquals("ok", api.invalidCondition());
            assertEquals("ok", api.invalidOutput());
            assertTrue(context.getBean(InMemoryAuditEventRepository.class).find(null, null, null).isEmpty());
            assertEquals(2.0, failures(context, "after_invoke"));
        }
    }

    @Test
    void shouldPreserveBusinessResultWhenAuditWriteFails() {
        try (AnnotationConfigApplicationContext context = start("alice", BrokenWriter.class)) {
            Api api = context.getBean(Api.class);
            RuntimeException failure = new IllegalArgumentException("original");
            assertEquals("ok", api.invalidOutput());
            assertNull(context.getBean(BrokenWriter.class).attempt);
            assertSame(failure, assertThrows(RuntimeException.class, () -> api.fail(failure)));
            assertNotNull(context.getBean(BrokenWriter.class).attempt);
            assertTrue(api.publish(new Command("config", null, new ArrayList<>(List.of(1)), null)).isSuccess());
            assertEquals(1.0, failures(context, "after_invoke"));
            assertEquals(2.0, failures(context, "write"));
        }
    }

    @Test
    void shouldRequireRecorderAndClockForCoreOnly() {
        for (boolean supplyClock : List.of(true, false)) {
            try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
                context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
                context.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
                context.registerBean(AuditPrincipalResolver.class, () -> (method, target, arguments) -> "alice");
                if (supplyClock) {
                    context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
                } else {
                    context.register(BrokenWriter.class);
                }
                context.register(AuditAutoConfiguration.class);
                BeanCreationException failure = assertThrows(BeanCreationException.class, context::refresh);
                assertTrue(failure.getMessage().contains(supplyClock ? "AuditRecorder" : "java.time.Clock"),
                        failure::getMessage);
            }
        }
    }

    @Test
    void shouldRequireTrustedResolverAndAWriterWhenEnabled() {
        for (boolean registerActor : List.of(true, false)) {
            try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
                context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
                context.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
                context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
                if (registerActor) {
                    context.registerBean(AuditPrincipalResolver.class, () -> (method, target, arguments) -> "alice");
                } else {
                    context.register(InMemoryAuditEventRepository.class);
                }
                context.register(AuditAutoConfiguration.class, AuditActuatorAutoConfiguration.class, Api.class);
                BeanCreationException failure = assertThrows(BeanCreationException.class, context::refresh);
                assertTrue(failure.getMessage().contains(registerActor ? "AuditEventRepository" : "AuditPrincipalResolver"),
                        failure::getMessage);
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
    void shouldKeepActorTemplatesCorrelationAndFailureTextAsIs() {
        try (AnnotationConfigApplicationContext context = start("13800001234", InMemoryAuditEventRepository.class)) {
            Api api = context.getBean(Api.class);
            assertEquals("email private@example.org", api.reject("internal-name", "13800001234").message());
            AuditEvent event = onlyEvent(context);
            assertEquals("13800001234", event.getPrincipal());
            assertEquals("internal-name.13800001234.FAILURE", event.getType());
            assertEquals("13800001234", event.getData().get("correlationId"));
            assertEquals(Map.of("note", "internal-name"), event.getData().get("input"));
            assertEquals(Map.of("errorCode", "42", "errorMessage", "email private@example.org"),
                    event.getData().get("output"));
        }
    }

    @Test
    void shouldSupportMigratedResultFields() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            Api api = context.getBean(Api.class);
            assertTrue(api.publishDraft(new DraftRequest("rev-1")).isSuccess());
            AuditEvent event = onlyEvent(context);
            assertEquals("INGRESS_DRAFT.gateway.draft.publish.SUCCESS", event.getType());
            assertEquals(Map.of("revision", "rev-1"), event.getData().get("input"));
            assertEquals(Map.of("outcome", "PUBLISHED", "snapshotVersion", "v2"), event.getData().get("output"));
        }
    }

    @Test
    void shouldPassMethodTargetTypeAndArgumentsToPrincipalResolver() throws Exception {
        List<Object[]> calls = new ArrayList<>();
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
            context.registerBean(AuditPrincipalResolver.class, () -> (method, target, arguments) -> {
                calls.add(new Object[] {method, target, arguments});
                return ((Command) arguments[0]).id();
            });
            context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
            context.register(AuditAutoConfiguration.class, AuditActuatorAutoConfiguration.class, Api.class,
                    InMemoryAuditEventRepository.class);
            context.refresh();
            assertTrue(context.getBean(Api.class)
                    .publish(new Command("config", "op-9", new ArrayList<>(List.of(1)), null)).isSuccess());
            AuditEvent event = onlyEvent(context);
            assertEquals("op-9", event.getPrincipal());
            assertEquals(1, calls.size());
            assertEquals(Api.class.getMethod("publish", Command.class), calls.get(0)[0]);
            assertEquals(Api.class, calls.get(0)[1]);
            assertEquals("op-9", ((Command) ((Object[]) calls.get(0)[2])[0]).id());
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

    @Test
    void shouldKeepOriginalFailureAndAttachRequiredWriteFailure() {
        try (AnnotationConfigApplicationContext context = start("alice", BrokenWriter.class)) {
            Api api = context.getBean(Api.class);
            IllegalStateException original = new IllegalStateException("business failure");
            assertSame(original, assertThrows(IllegalStateException.class, () -> api.requiredFailure(original)));
            assertEquals(1, original.getSuppressed().length);
            assertTrue(original.getSuppressed()[0] instanceof FrameworkException);
            assertEquals("private-test-marker", original.getSuppressed()[0].getCause().getMessage());
            assertEquals(1.0, failures(context, "write"));
        }
    }

    @Test
    void shouldReportRequiredOutputFailureInsteadOfReturningSuccess() {
        try (AnnotationConfigApplicationContext context = start("alice", InMemoryAuditEventRepository.class)) {
            FrameworkException failure = assertThrows(FrameworkException.class,
                    () -> context.getBean(Api.class).requiredOutput());
            assertEquals("100540", failure.getErrorCode());
            assertEquals(1.0, failures(context, "after_invoke"));
            assertTrue(context.getBean(InMemoryAuditEventRepository.class).find(null, null, null).isEmpty());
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
        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "config", action = "fail")
        public void requiredFailure(RuntimeException failure) {
            throw failure;
        }

        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "config", action = "output",
                onReturnSuccess = @Audit.Field(name = "value", value = "missing"))
        public String requiredOutput() {
            return "ok";
        }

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
            List<Integer> result = new ArrayList<>(cmd.versions());
            result.add(2);
            return Result.success(result);
        }

        @Audit(resourceType = "config", action = "mutate",
                input = @Audit.Field(name = "versions", value = "#cmd.versions"),
                onReturnSuccess = @Audit.Field(name = "versions", value = "#root"))
        public List<Integer> mutate(Command cmd) {
            cmd.versions().add(2);
            if (cmd.id() == null) {
                throw new IllegalArgumentException("missing id");
            }
            return cmd.versions();
        }

        @Audit(resourceType = "config", action = "echo",
                onReturnSuccess = @Audit.Field(name = "values", value = "#root"))
        public List<Object> echo(List<Object> values) {
            return values;
        }

        @Audit(resourceType = "config", action = "numeric", correlationId = "#count")
        public String numeric(long count) {
            return "ok";
        }

        @Audit(resourceType = "config", action = "inputError",
                input = @Audit.Field(name = "x", value = "#cmd.missing"))
        public String inputExpressionFails(Command cmd) {
            return "ok";
        }

        @Audit(resourceType = "config", action = "nested",
                input = @Audit.Field(name = "values", value = "#values"))
        public String nested(List<Object> values) {
            return "ok";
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
