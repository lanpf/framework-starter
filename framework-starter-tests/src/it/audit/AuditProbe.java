package probe;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.audit.AuditRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

@EnableAutoConfiguration
public class AuditProbe {
    public static void verify() {
        try (AnnotationConfigApplicationContext disabled = new AnnotationConfigApplicationContext(AuditProbe.class)) {
            if (!disabled.containsBean("requiredAuditDeclarationCheck") || disabled.containsBean("auditInterceptor")) {
                throw new AssertionError("Disabled auditing must only check required declarations");
            }
        }
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("probe", Map.of("framework.audit.enabled", true)));
            context.register(AuditProbe.class, Operation.class, Writer.class);
            context.registerBean(Clock.class, () -> Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
            context.registerBean(AuditPrincipalResolver.class, () -> (method, target, arguments) -> "probe");
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.refresh();
            if (context.containsBean("requiredAuditDeclarationCheck") || !context.containsBean("auditInterceptor")) {
                throw new AssertionError("Enabled auditing must select the interceptor branch");
            }
            if (!context.getBeansOfType(MeterRegistry.class).isEmpty()) {
                throw new AssertionError("Expected no metrics backend");
            }
            Operation operation = context.getBean(Operation.class);
            operation.run();
            try {
                operation.required();
                throw new AssertionError("Expected a required audit failure");
            } catch (RuntimeException failure) {
                if (!(failure.getCause() instanceof IllegalStateException)) {
                    throw failure;
                }
            }
            List<AuditRecord> records = context.getBean(Writer.class).records;
            if (records.size() != 1 || !"probe".equals(records.get(0).getPrincipal())
                    || !"{}".equals(records.get(0).input()) || !"{}".equals(records.get(0).output())
                    || !Instant.EPOCH.equals(records.get(0).getTimestamp())
                    || records.get(0).getOutcome() != AuditRecord.Outcome.SUCCESS) {
                throw new AssertionError("Expected one confirmed method audit");
            }
        }
    }

    public static class Operation {
        @Audit(resourceType = "probe", action = "run")
        public void run() {}

        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "probe", action = "required")
        public void required() {}
    }

    public static class Writer implements AuditRecorder<AuditRecord> {
        private final List<AuditRecord> records = new ArrayList<>();

        @Override
        public void record(AuditRecord record) {
            if (record.policy() == AuditPolicy.REQUIRED) {
                throw new IllegalStateException("writer unavailable");
            }
            records.add(record);
        }
    }
}
