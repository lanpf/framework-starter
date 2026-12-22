package com.cloud.framework.starter.audit.actuator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

class ActuatorAuditEventAssemblerTest {
    private static final Instant EVENT_TIME = Instant.parse("2026-12-11T08:30:00Z");
    private final ActuatorAuditEventAssembler assembler = new ActuatorAuditEventAssembler(
            Clock.fixed(EVENT_TIME, ZoneOffset.UTC), new ObjectMapper(), new HttpAuditOperationResolver(),
            (method, arguments) -> arguments.length == 1 && arguments[0] instanceof PublishCommand command
                    ? Optional.ofNullable(command.userId()) : Optional.empty());

    @Test
    void shouldAssembleSuccessUsingTheHttpMappingAndTrustedPrincipal() throws NoSuchMethodException {
        Plan plan = compile("publish", PublishCommand.class);
        List<String> apps = new ArrayList<>(List.of("demo"));
        PublishCommand command = new PublishCommand("user-42", "op-123", "rev-42", apps);
        Prepared prepared = assembler.prepare(plan, new Object[]{command});
        apps.add("after-capture");
        List<String> routes = new ArrayList<>(List.of("route-a"));

        ActuatorAuditEvent event = assembler.returned(prepared,
                ResponseEntity.badRequest().body(Result.success(new Publication(13, routes))));
        routes.clear();

        assertEquals("INGRESS_DRAFT.gateway.draft.publish.SUCCESS", event.getType());
        assertEquals("user-42", event.getPrincipal());
        assertEquals(EVENT_TIME, event.getTimestamp());
        assertEquals(Map.of(
                "resourceType", "INGRESS_DRAFT",
                "operation", "gateway.draft.publish",
                "correlationId", "op-123",
                "inputPayload", Map.of("expectedSourceRevision", "rev-42", "apps", List.of("demo")),
                "outputPayload", Map.of("snapshotVersion", 13, "routes", List.of("route-a"))), event.getData());
        Map<?, ?> output = (Map<?, ?>) event.getData().get("outputPayload");
        List<?> capturedRoutes = (List<?>) output.get("routes");
        assertThrows(UnsupportedOperationException.class, output::clear);
        assertThrows(UnsupportedOperationException.class, capturedRoutes::clear);
    }

    @Test
    void shouldReuseAFailureResultOverTheSuccessfulHttpStatus() throws NoSuchMethodException {
        Plan plan = compile("publish", PublishCommand.class);
        Prepared prepared = assembler.prepare(plan,
                new Object[]{new PublishCommand("user-42", "op-123", "rev-42", List.of())});
        ActuatorAuditEvent event = assembler.returned(prepared,
                ResponseEntity.ok(Result.failure("409", "Revision changed")));

        assertEquals("INGRESS_DRAFT.gateway.draft.publish.FAILURE", event.getType());
        assertEquals(Map.of("errorCode", "409", "errorMessage", "Revision changed"),
                event.getData().get("outputPayload"));
    }

    @Test
    void shouldUseFixedPrincipalAndNormalizeUnknownHttpErrors() throws NoSuchMethodException {
        Prepared prepared = assembler.prepare(compile("initialize"), new Object[0]);

        ActuatorAuditEvent event = assembler.returned(prepared, ResponseEntity.status(599).body("private body"));

        assertEquals("INGRESS_SNAPSHOT.gateway.snapshot.initialize.FAILURE", event.getType());
        assertEquals("system", event.getPrincipal());
        UUID.fromString((String) event.getData().get("correlationId"));
        assertEquals(Map.of(), event.getData().get("inputPayload"));
        assertEquals(Map.of("errorCode", "599", "errorMessage", "Unknown HTTP Error"),
                event.getData().get("outputPayload"));
    }

    @Test
    void shouldAssembleSuccessForNoContent() throws NoSuchMethodException {
        Prepared prepared = assembler.prepare(compile("initialize"), new Object[0]);

        ActuatorAuditEvent event = assembler.returned(prepared, ResponseEntity.noContent().build());

        assertEquals("INGRESS_SNAPSHOT.gateway.snapshot.initialize.SUCCESS", event.getType());
        assertEquals(Map.of(), event.getData().get("outputPayload"));
    }

    @Test
    void shouldApplyTheConfiguredErrorFieldsToAnException() throws NoSuchMethodException {
        Prepared prepared = assembler.prepare(compile("revert"), new Object[0]);
        FrameworkException failure = FrameworkException.illegalState("Restore unavailable");

        ActuatorAuditEvent event = assembler.failed(prepared, failure);

        assertEquals("INGRESS_SNAPSHOT.gateway.snapshot.revert.FAILURE", event.getType());
        assertEquals(Map.of("reason", failure.getErrorMessage()), event.getData().get("outputPayload"));
    }

    @Test
    void shouldRespectExplicitlyEmptyErrorFields() throws NoSuchMethodException {
        Prepared prepared = assembler.prepare(compile("skipErrorPayload"), new Object[0]);

        ActuatorAuditEvent event = assembler.failed(prepared, new IllegalStateException("private diagnostic"));

        assertEquals("INGRESS_SNAPSHOT.gateway.snapshot.check.FAILURE", event.getType());
        assertEquals(Map.of(), event.getData().get("outputPayload"));
    }

    @Test
    void shouldRejectMissingTrustedPrincipalOrExplicitCorrelationIdDuringPreparation() throws NoSuchMethodException {
        Plan plan = compile("publish", PublishCommand.class);

        FrameworkException unresolvedPrincipal = assertThrows(FrameworkException.class,
                () -> assembler.prepare(plan, new Object[]{new PublishCommand(null, "op-1", "rev-42", List.of())}));
        FrameworkException missingCorrelation = assertThrows(FrameworkException.class,
                () -> assembler.prepare(plan, new Object[]{new PublishCommand("user-42", null, "rev-42", List.of())}));

        assertEquals(FrameworkError.ILLEGAL_STATE.getErrorCode(), unresolvedPrincipal.getErrorCode());
        assertEquals("Audit correlationId expression must resolve to a nonblank string", missingCorrelation.getMessage());
    }

    @Test
    void shouldRejectUnknownArgumentVariablesAtCompileTime() {
        FrameworkException payload = assertThrows(FrameworkException.class, () -> compile("unknownInput", String.class));
        FrameworkException correlation = assertThrows(FrameworkException.class, () -> compile("unknownCorrelation", String.class));
        FrameworkException output = assertThrows(FrameworkException.class, () -> compile("outputReferencesInput", String.class));

        assertEquals("Unknown audit argument variable '#typo'", payload.getMessage());
        assertEquals("Unknown audit argument variable '#p0'", correlation.getMessage());
        assertEquals("Unknown audit argument variable '#value'", output.getMessage());
    }

    @Test
    void shouldRejectAnAuditedMethodWithoutAnOperation() {
        FrameworkException failure = assertThrows(FrameworkException.class, () -> compile("unmapped"));

        assertEquals(FrameworkError.ILLEGAL_STATE.getErrorCode(), failure.getErrorCode());
    }

    @Test
    void shouldRejectAnOutputPayloadAboveTheContainerLimit() throws NoSuchMethodException {
        Prepared prepared = assembler.prepare(compile("publish", PublishCommand.class),
                new Object[]{new PublishCommand("user-42", "op-123", "rev-42", List.of())});

        assertThrows(FrameworkException.class, () -> assembler.returned(prepared,
                new Publication(13, Collections.nCopies(257, "route"))));
    }

    @Test
    void shouldRejectAnInputPayloadAboveTheEncodedByteLimit() throws NoSuchMethodException {
        Plan plan = compile("publish", PublishCommand.class);
        PublishCommand command = new PublishCommand("user-42", "op-123", "a".repeat(16 * 1024), List.of());

        assertThrows(FrameworkException.class, () -> assembler.prepare(plan, new Object[]{command}));
    }

    @Test
    void shouldPreserveSelectedEmptyValuesWithANonEmptyApplicationMapper() throws NoSuchMethodException {
        ObjectMapper mapper = new ObjectMapper().setDefaultPropertyInclusion(JsonInclude.Include.NON_EMPTY);
        ActuatorAuditEventAssembler audit = new ActuatorAuditEventAssembler(Clock.fixed(EVENT_TIME, ZoneOffset.UTC),
                mapper, (method, target) -> Optional.empty(), (method, arguments) -> Optional.empty());
        Plan plan = audit.compile(AuditedMethods.class.getDeclaredMethod("selectWholeResult"), AuditedMethods.class);
        Prepared prepared = audit.prepare(plan, new Object[0]);

        ActuatorAuditEvent event = audit.returned(prepared, List.of());

        assertEquals(Map.of("result", List.of()), event.getData().get("outputPayload"));
    }

    @Test
    void shouldPreserveExactDecimalValuesInThePayload() throws NoSuchMethodException {
        Prepared prepared = assembler.prepare(compile("selectWholeResult"), new Object[0]);
        BigDecimal amount = new BigDecimal("1234567890.1234567890123456789");

        ActuatorAuditEvent event = assembler.returned(prepared, Map.of("amount", amount));

        assertEquals(Map.of("result", Map.of("amount", amount)), event.getData().get("outputPayload"));
    }

    @Test
    void shouldRejectAnOutputPayloadAboveTheNestingLimit() throws NoSuchMethodException {
        Prepared prepared = assembler.prepare(compile("selectWholeResult"), new Object[0]);
        Object nested = "value";
        for (int i = 0; i < 16; i++) {
            nested = List.of(nested);
        }
        Object value = nested;

        assertThrows(FrameworkException.class, () -> assembler.returned(prepared, value));
    }

    private Plan compile(String methodName, Class<?>... parameterTypes) throws NoSuchMethodException {
        Method method = AuditedMethods.class.getDeclaredMethod(methodName, parameterTypes);
        return assembler.compile(method, AuditedMethods.class);
    }

    record PublishCommand(String userId, String correlationId, String expectedSourceRevision, List<String> apps) { }

    record Publication(int snapshotVersion, List<String> routes) { }

    @RestController
    static class AuditedMethods {
        @PostMapping(name = "gateway.draft.publish")
        @Audit(resourceType = "INGRESS_DRAFT", correlationId = "#command.correlationId",
                input = {@Audit.Field("#command.expectedSourceRevision"), @Audit.Field("#command.apps")},
                output = @Audit.Output(onSuccess = {@Audit.Field("snapshotVersion"), @Audit.Field("routes")}))
        void publish(PublishCommand command) { }

        @Audit(resourceType = "INGRESS_SNAPSHOT", operation = "gateway.snapshot.initialize", principal = "system")
        void initialize() { }

        @Audit(resourceType = "INGRESS_SNAPSHOT", operation = "gateway.snapshot.revert", principal = "system",
                output = @Audit.Output(onError = @Audit.Field(value = "errorMessage", name = "reason")))
        void revert() { }

        @Audit(resourceType = "INGRESS_SNAPSHOT", operation = "gateway.snapshot.check", principal = "system",
                output = @Audit.Output(onError = {}))
        void skipErrorPayload() { }

        @Audit(resourceType = "INGRESS_SNAPSHOT", principal = "system")
        void unmapped() { }

        @Audit(resourceType = "INGRESS_SNAPSHOT", operation = "gateway.snapshot.check", principal = "system",
                input = @Audit.Field("#typo"))
        void unknownInput(String value) { }

        @Audit(resourceType = "INGRESS_SNAPSHOT", operation = "gateway.snapshot.check", principal = "system",
                correlationId = "#p0")
        void unknownCorrelation(String value) { }

        @Audit(resourceType = "INGRESS_SNAPSHOT", operation = "gateway.snapshot.check", principal = "system",
                output = @Audit.Output(onSuccess = @Audit.Field("#value")))
        void outputReferencesInput(String value) { }

        @Audit(resourceType = "INGRESS_SNAPSHOT", operation = "gateway.snapshot.read", principal = "system",
                output = @Audit.Output(onSuccess = @Audit.Field(value = "#root", name = "result")))
        void selectWholeResult() { }
    }
}
