package probe;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.audit.AuditRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.cloud.framework.audit.AuditRecorder;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.actuate.audit.AuditEvent;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

@EnableAutoConfiguration
public class AuditProbe {
    public static void verify() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("probe", Map.of("framework.audit.enabled", true)));
            context.register(AuditProbe.class, InMemoryAuditEventRepository.class, Client.class);
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.refresh();
            Client client = context.getBean(Client.class);
            try {
                client.recorder().record(new Entry("probe", Instant.EPOCH, "resource", "run",
                        AuditPolicy.BEST_EFFORT, null, null, "{}", "{}"));
                throw new AssertionError("Missing audit outcome accepted");
            } catch (FrameworkException failure) {
                if (!"100001".equals(failure.getErrorCode())) {
                    throw failure;
                }
            }
            client.recorder().record(new Entry("probe", Instant.EPOCH, "resource", "run",
                    AuditPolicy.BEST_EFFORT, AuditRecord.Outcome.SUCCESS, null, "{\"id\":7}", "{}"));
            List<AuditEvent> events = context.getBean(InMemoryAuditEventRepository.class).find(null, null, null);
            if (events.size() != 1 || !"resource.run.SUCCESS".equals(events.get(0).getType())
                    || !Map.of("input", Map.of("id", 7), "output", Map.of()).equals(events.get(0).getData())
                    || !"probe".equals(events.get(0).getPrincipal())) {
                throw new AssertionError("Expected one Actuator audit event");
            }
        }
    }

    record Client(AuditRecorder<AuditRecord> recorder) {}

    record Entry(String getPrincipal, Instant getTimestamp, String getResourceType, String getAction,
                 AuditPolicy getPolicy, Outcome getOutcome, String getCorrelationId, String getInput, String getOutput) implements AuditRecord {}
}
