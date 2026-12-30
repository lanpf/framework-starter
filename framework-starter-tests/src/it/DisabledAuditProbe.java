package probe;

import com.cloud.framework.audit.AuditRecorder;
import java.util.Map;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

/** 在不提供 Jackson 的独立进程中验证关闭审计不触发默认实现的类加载。 */
@EnableAutoConfiguration
public class DisabledAuditProbe {
    public static void main(String[] args) {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(DisabledAuditProbe.class)) {
            if (context.containsBean("auditInterceptor") || !context.getBeansOfType(AuditRecorder.class).isEmpty()) {
                throw new AssertionError("Disabled auditing must not register an interceptor or a recorder");
            }
        }
        String property = "framework.audit.enabled";
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("invalid", Map.of(property, "typo")));
            context.register(DisabledAuditProbe.class);
            try {
                context.refresh();
                throw new AssertionError("Expected invalid audit switch to fail startup");
            } catch (RuntimeException error) {
                for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                    if (cause instanceof com.cloud.framework.kernel.error.FrameworkException failure
                            && "100004".equals(failure.getErrorCode()) && failure.getMessage().contains(property)) {
                        return;
                    }
                }
                throw error;
            }
        }
    }
}
