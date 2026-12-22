package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.lang.reflect.Method;
import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.Advisor;
import org.springframework.aop.scope.ScopedObject;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Role;
import org.springframework.core.annotation.AnnotatedElementUtils;

/** 仅在显式启用时装配同步方法审计。 */
@AutoConfiguration
@Import(AuditProxyRegistrar.class)
@ConditionalOnProperty(prefix = "framework.audit", name = "enabled", havingValue = "true")
public class AuditActuatorAutoConfiguration {

    @Bean
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RequestMapping")
    @ConditionalOnMissingBean(AuditActionResolver.class)
    AuditActionResolver httpAuditActionResolver() {
        return new HttpAuditActionResolver();
    }

    @Bean
    AuditFailureProfile resultAuditFailureProfile() {
        return new ResultAuditFailureProfile();
    }

    @Bean
    AuditFailureProfile defaultAuditFailureProfile() {
        return new DefaultAuditFailureProfile();
    }

    @Bean
    AuditDefinitionFactory auditDefinitionFactory(
            ObjectProvider<AuditActionResolver> actions, List<AuditFailureProfile> profiles) {
        // 稳定排序保留自定义规则之间的 Spring 顺序，内置规则始终排在其后。
        List<AuditFailureProfile> ordered = profiles.stream()
                .sorted(Comparator.comparingInt(AuditActuatorAutoConfiguration::priority)).toList();
        return new AuditDefinitionFactory(actions.getIfAvailable(), ordered);
    }

    @Bean
    AuditDefinitionRegistry auditDefinitionRegistry() {
        return new AuditDefinitionRegistry();
    }

    @Bean
    @Lazy(false)
    AuditDefinitionScanner auditDefinitionScanner(ConfigurableListableBeanFactory beans,
            AuditDefinitionFactory factory, AuditDefinitionRegistry registry) {
        return new AuditDefinitionScanner(beans, factory, registry);
    }

    @Bean
    @ConditionalOnMissingBean(AuditRecorder.class)
    AuditRecorder<AuditRecord> actuatorAuditRecorder(AuditEventRepository repository) {
        return new ActuatorAuditRecorder(repository);
    }

    @Bean
    @Lazy(false)
    AuditInterceptor auditInterceptor(AuditDefinitionRegistry definitions, AuditPrincipalResolver principals,
            AuditRecorder<AuditRecord> recorder, ObjectProvider<Clock> clocks, ObjectProvider<MeterRegistry> meters,
            ObjectProvider<AuditValueProtector> protectors, ObjectProvider<AuditFailureHandoff> handoffs,
            @Value("${framework.audit.handoff-required:false}") boolean required) {
        return new AuditInterceptor(definitions, principals, recorder, clocks.getIfAvailable(Clock::systemUTC),
                meters.getIfAvailable(() -> Metrics.globalRegistry), protectors.getIfAvailable(() -> (field, value) -> value),
                required ? handoffs.getObject() : handoffs.getIfAvailable());
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor methodAuditAdvisor(ObjectProvider<AuditInterceptor> interceptor) {
        // 代理创建早于启动扫描。此处只识别注解，调用时再取已发布的定义。
        StaticMethodMatcherPointcut pointcut = new StaticMethodMatcherPointcut() {
            @Override
            public boolean matches(Method method, Class<?> targetClass) {
                return !ScopedObject.class.isAssignableFrom(targetClass)
                        && AnnotatedElementUtils.hasAnnotation(AopUtils.getMostSpecificMethod(method, targetClass),
                                Audit.class);
            }
        };
        MethodInterceptor advice = invocation -> interceptor.getObject().invoke(invocation);
        return new DefaultPointcutAdvisor(pointcut, advice);
    }

    private static int priority(AuditFailureProfile profile) {
        if (profile instanceof DefaultAuditFailureProfile) {
            return 2;
        }
        return profile instanceof ResultAuditFailureProfile ? 1 : 0;
    }

    private static final class DefaultAuditFailureProfile implements AuditFailureProfile {
        @Override
        public boolean supports(Method method) {
            return true;
        }
    }
}
