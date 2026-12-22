package com.cloud.framework.starter.audit.actuator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditOperationResolver;
import com.cloud.framework.audit.AuditPrincipalResolver;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.audit.actuator.aa.ActuatorAuditListener;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.actuate.audit.AuditEvent;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.boot.actuate.audit.listener.AuditApplicationEvent;
import org.springframework.core.ResolvableType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

class AuditAdvisorTest {
    @Test
    void writesOneEventAndFreezesSelectedInputBeforeCallingTheMethod() {
        Fixture fixture = new Fixture();
        Operations target = fixture.proxy();
        List<String> labels = new ArrayList<>(List.of("before"));
        Result<Publication> result = target.publish(new PublishCommand("rev-42", labels)).getBody();

        assertTrue(result.isSuccess());
        assertEquals(List.of("before", "after"), labels);
        AuditEvent event = fixture.events().get(0);
        assertEquals(1, fixture.events().size());
        assertEquals("gateway.draft.publish.SUCCESS", event.getType());
        assertEquals("trusted-user", event.getPrincipal());
        assertEquals("INGRESS_DRAFT", event.getData().get("resourceType"));
        assertEquals(Map.of("expectedSourceRevision", "rev-42", "labels", List.of("before")),
                event.getData().get("inputPayload"));
        assertEquals(Map.of("snapshotVersion", 13L), event.getData().get("outputPayload"));
        assertFalse(event.getData().containsKey("phase"));
        assertTrue(fixture.advisor.currentInvocation().isEmpty());
    }

    @Test
    void normalizesScalarResultFailureAndThrownException() {
        Fixture fixture = new Fixture();
        Operations target = fixture.proxy();

        assertEquals(13L, target.version());
        assertEquals("409", target.rejected().getCode());
        assertThrows(FrameworkException.class, target::invalid);

        assertEquals(Map.of("version", 13L),
                fixture.repository.find(null, null, "snapshot.version.SUCCESS").get(0).getData().get("outputPayload"));
        assertEquals(Map.of("errorCode", "409", "errorMessage", "revision changed"),
                fixture.repository.find(null, null, "snapshot.rejected.FAILURE").get(0).getData().get("outputPayload"));
        assertEquals(Map.of("errorCode", FrameworkError.ILLEGAL_STATE.errorCode(),
                        "errorMessage", FrameworkError.ILLEGAL_STATE.errorMessage()),
                fixture.repository.find(null, null, "snapshot.invalid.FAILURE").get(0).getData().get("outputPayload"));
    }

    @Test
    void reportsStoreFailuresWithoutChangingTheMethodResult() {
        Fixture fixture = new Fixture();
        fixture.beans.addBean("auditRecorder", new AuditRecorder<AuditEvent>() {
            @Override
            public void record(AuditEvent record) {
                throw new IllegalStateException("unavailable");
            }
        });

        assertEquals(13L, fixture.proxy().version());
        assertEquals(1.0, fixture.meters.counter("framework.audit.record.failures", "phase", "SUCCESS").count());
        assertTrue(fixture.advisor.currentInvocation().isEmpty());
    }

    @Test
    void rejectsUnknownPathsAndAsynchronousMethods() throws Exception {
        Fixture fixture = new Fixture();

        assertThrows(IllegalStateException.class, () -> fixture.advisor().validate(
                Operations.class.getMethod("badPath", PublishCommand.class), Operations.class));
        assertThrows(IllegalStateException.class, () -> fixture.advisor().validate(
                Operations.class.getMethod("unsupported"), Operations.class));
    }

    @Test
    void ignoresForeignActuatorEventsAndRequiresOneSynchronousWriter() {
        Fixture fixture = new Fixture();
        fixture.listener.onApplicationEvent(new AuditApplicationEvent(
                new AuditEvent(Instant.now(), "other", "AUTHENTICATION_FAILURE", Map.of())));

        assertTrue(fixture.events().isEmpty());
        fixture.proxy().version();
        assertEquals(1, fixture.events().size());
    }

    @RestController
    public static class Operations {
        @PostMapping(path = "/draft/publish", name = "gateway.draft.publish")
        @Audit(resourceType = "INGRESS_DRAFT",
                inputPayload = {@Audit.Field("command.expectedSourceRevision"), @Audit.Field("command.labels")},
                outputPayload = @Audit.Field("snapshotVersion"))
        public ResponseEntity<Result<Publication>> publish(PublishCommand command) {
            command.labels().add("after");
            return ResponseEntity.ok(Result.success(new Publication(13)));
        }

        @Audit(resourceType = "SNAPSHOT", operation = "snapshot.version",
                outputPayload = @Audit.Field(value = "$", name = "version"))
        public long version() {
            return 13;
        }

        @Audit(resourceType = "SNAPSHOT", operation = "snapshot.rejected")
        public Result<Void> rejected() {
            return Result.failure("409", "revision changed");
        }

        @Audit(resourceType = "SNAPSHOT", operation = "snapshot.invalid")
        public void invalid() {
            throw FrameworkException.illegalState("internal details");
        }

        @Audit(resourceType = "SNAPSHOT", operation = "snapshot.path", inputPayload = @Audit.Field("command.typo"))
        public void badPath(PublishCommand command) { }

        @Audit(resourceType = "SNAPSHOT", operation = "snapshot.async")
        public CompletionStage<Publication> unsupported() {
            throw new UnsupportedOperationException();
        }
    }

    public record PublishCommand(String expectedSourceRevision, List<String> labels) { }

    public record Publication(long snapshotVersion) { }

    private static final class Fixture {
        private final StaticListableBeanFactory beans = new StaticListableBeanFactory();
        private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
        private final InMemoryAuditEventRepository repository = new InMemoryAuditEventRepository();
        private final ActuatorAuditListener listener = new ActuatorAuditListener(repository);
        private final AuditAdvisor advisor = advisor();

        private Fixture() {
            beans.addBean("auditRecorder", new ActuatorAuditRecorder(event ->
                    listener.onApplicationEvent((AuditApplicationEvent) event)));
            beans.addBean("operationResolver", new HttpAuditOperationResolver());
            beans.addBean("principalResolver", (AuditPrincipalResolver) (method, arguments) -> Optional.of("trusted-user"));
            beans.addBean("mapper", new ObjectMapper());
            beans.addBean("meters", meters);
        }

        private AuditAdvisor advisor() {
            return new AuditAdvisor(beans.getBeanProvider(ResolvableType.forClassWithGenerics(AuditRecorder.class, AuditEvent.class)),
                    beans.getBeanProvider(AuditOperationResolver.class), beans.getBeanProvider(AuditPrincipalResolver.class),
                    beans.getBeanProvider(ObjectMapper.class), beans.getBeanProvider(MeterRegistry.class),
                    beans.getBeanProvider(Clock.class));
        }

        private Operations proxy() {
            ProxyFactory factory = new ProxyFactory(new Operations());
            factory.addAdvisor(advisor);
            return (Operations) factory.getProxy();
        }

        private List<AuditEvent> events() {
            return repository.find(null, null, null);
        }
    }
}
