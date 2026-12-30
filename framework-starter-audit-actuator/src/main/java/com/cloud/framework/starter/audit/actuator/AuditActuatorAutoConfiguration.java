package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.audit.actuator.recorder.ActuatorAuditRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

/** 启用方法审计时提供基于 Actuator 仓库的默认写入器，可被应用的 AuditRecorder 替换。 */
@AutoConfiguration
@Lazy(false)
public class AuditActuatorAutoConfiguration implements EnvironmentAware {

    // 非法值不会命中任何 @ConditionalOnProperty 分支，必须在外层入口拒绝。
    @Override
    public void setEnvironment(Environment environment) {
        String enabled = environment.getProperty("framework.audit.enabled");
        if (enabled != null && !"true".equalsIgnoreCase(enabled) && !"false".equalsIgnoreCase(enabled)) {
            throw FrameworkException.configurationInvalid("framework.audit.enabled must be true or false");
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "framework.audit", name = "enabled", havingValue = "true")
    static class RecorderConfiguration {
        /**
         * 从方法返回类型推断完整泛型，专用记录写入器不能替代通用方法审计写入器。
         */
        @Bean
        @ConditionalOnMissingBean
        AuditRecorder<AuditRecord> actuatorAuditRecorder(AuditEventRepository repository, ObjectMapper mapper) {
            return new ActuatorAuditRecorder(repository, mapper);
        }
    }
}
