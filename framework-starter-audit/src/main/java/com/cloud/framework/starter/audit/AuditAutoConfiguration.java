package com.cloud.framework.starter.audit;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.audit.definition.AuditDefinitionFactory;
import com.cloud.framework.starter.audit.definition.AuditDefinitionRegistry;
import com.cloud.framework.starter.audit.definition.AuditDefinitionScanner;
import com.cloud.framework.starter.audit.definition.AuditReturnFailureProfile;
import com.cloud.framework.starter.audit.definition.ResultAuditReturnFailureProfile;
import com.cloud.framework.starter.audit.failure.AuditFailureHandler;
import com.cloud.framework.starter.audit.failure.DefaultAuditFailureHandler;
import com.cloud.framework.starter.audit.invocation.AuditInterceptor;
import com.cloud.framework.starter.audit.invocation.AuditSnapshotter;
import com.cloud.framework.starter.audit.invocation.JacksonAuditSnapshotter;
import com.cloud.framework.starter.audit.resolver.AuditActionResolver;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import com.cloud.framework.starter.audit.resolver.HttpAuditActionResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;

import java.lang.reflect.Method;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.Executor;

import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.Advisor;
import org.springframework.aop.scope.ScopedObject;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.task.ThreadPoolTaskExecutorBuilder;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Role;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 按审计开关选择同步方法审计或强制声明检查。 */
@AutoConfiguration
@Lazy(false)
public class AuditAutoConfiguration implements EnvironmentAware {

    // 非法值不会命中任何 @ConditionalOnProperty 分支，必须在外层入口拒绝。
    @Override
    public void setEnvironment(Environment environment) {
        String enabled = environment.getProperty("framework.audit.enabled");
        if (enabled != null && !"true".equalsIgnoreCase(enabled) && !"false".equalsIgnoreCase(enabled)) {
            throw FrameworkException.configurationInvalid("framework.audit.enabled must be true or false");
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(AuditProxyRegistrar.class)
    @ConditionalOnProperty(prefix = "framework.audit", name = "enabled", havingValue = "true")
    static class AuditEnabledConfiguration {
        @Bean
        @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RequestMapping")
        @ConditionalOnMissingBean(AuditActionResolver.class)
        AuditActionResolver httpAuditActionResolver() {
            return new HttpAuditActionResolver();
        }

        @Bean
        AuditReturnFailureProfile resultAuditReturnFailureProfile() {
            return new ResultAuditReturnFailureProfile();
        }

        @Bean
        AuditDefinitionFactory auditDefinitionFactory(
                ObjectProvider<AuditActionResolver> actionResolvers, List<AuditReturnFailureProfile> returnFailureProfiles) {
            return new AuditDefinitionFactory(actionResolvers.getIfAvailable(), returnFailureProfiles);
        }

        @Bean
        AuditDefinitionRegistry auditDefinitionRegistry() {
            return new AuditDefinitionRegistry();
        }

        @Bean
        @Lazy(false)
        AuditDefinitionScanner auditDefinitionScanner(ConfigurableListableBeanFactory beanFactory,
                                                      AuditDefinitionFactory definitionFactory, AuditDefinitionRegistry definitionRegistry) {
            return new AuditDefinitionScanner(beanFactory, definitionFactory, definitionRegistry);
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(ObjectMapper.class)
        static class JacksonConfiguration {
            @Bean
            @ConditionalOnMissingBean(AuditSnapshotter.class)
            AuditSnapshotter auditSnapshotter(ObjectMapper mapper) {
                return new JacksonAuditSnapshotter(mapper);
            }
        }

        // 仅供显式限定的诊断路径使用，避免影响 Boot 默认执行器及业务注入。
        @Bean(name = AuditFailureHandler.AUDIT_FAILURE_EXECUTOR_BEAN_NAME, defaultCandidate = false)
        @ConditionalOnMissingBean(value = AuditFailureHandler.class, name = AuditFailureHandler.AUDIT_FAILURE_EXECUTOR_BEAN_NAME)
        ThreadPoolTaskExecutor auditFailureTaskExecutor(ObjectProvider<ThreadPoolTaskExecutorBuilder> builder) {
            return builder.getIfUnique(ThreadPoolTaskExecutorBuilder::new)
                    .threadNamePrefix("audit-failure-")
                    .corePoolSize(1)
                    .maxPoolSize(1)
                    .queueCapacity(1024)
                    .build();
        }

        @Bean
        @ConditionalOnMissingBean(AuditFailureHandler.class)
        AuditFailureHandler auditFailureHandler(ObjectProvider<MeterRegistry> meters,
                                                @Qualifier(AuditFailureHandler.AUDIT_FAILURE_EXECUTOR_BEAN_NAME) Executor executor) {
            return new DefaultAuditFailureHandler(meters.getIfAvailable(), executor);
        }

        @Bean
        @Lazy(false)
        AuditInterceptor auditInterceptor(AuditDefinitionRegistry definitionRegistry,
                                          AuditPrincipalResolver principalResolver,
                                          AuditSnapshotter snapshotter,
                                          AuditRecorder<AuditRecord> recorder,
                                          AuditFailureHandler failureHandler,
                                          Clock clock) {
            return new AuditInterceptor(definitionRegistry, principalResolver, snapshotter, recorder,
                    clock, failureHandler);
        }

        @Bean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        static Advisor methodAuditAdvisor(ObjectProvider<AuditInterceptor> interceptor) {
            // 代理创建早于启动扫描。此处只识别注解，调用时再按实际类型解析定义。
            StaticMethodMatcherPointcut pointcut = new StaticMethodMatcherPointcut() {
                @Override
                public boolean matches(Method method, Class<?> targetClass) {
                    return !ScopedObject.class.isAssignableFrom(targetClass)
                            && AnnotatedElementUtils.hasAnnotation(
                                    AopUtils.getMostSpecificMethod(method, targetClass), Audit.class);
                }
            };
            MethodInterceptor advice = invocation -> interceptor.getObject().invoke(invocation);
            return new DefaultPointcutAdvisor(pointcut, advice);
        }
    }

    /** 禁止关闭审计时静默跳过已声明的强制审计。 */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "framework.audit", name = "enabled", havingValue = "false", matchIfMissing = true)
    static class AuditDisabledConfiguration {

        @Bean
        @Lazy(false)
        SmartInitializingSingleton requiredAuditDeclarationCheck(ConfigurableListableBeanFactory beans) {
            return () -> AuditDefinitionScanner.checkDisabled(beans);
        }
    }
}
