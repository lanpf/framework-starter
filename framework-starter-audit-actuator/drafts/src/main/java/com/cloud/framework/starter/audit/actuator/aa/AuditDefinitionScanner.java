package com.cloud.framework.starter.audit.actuator.aa;

import com.example.framework.audit.actuator.AuditDefinitionRegistry;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.util.ClassUtils;

/** 每个 Bean 初始化后扫描其 {@code @Audit} 方法，使声明错误在启动期暴露。 */
final class AuditDefinitionScanner implements BeanPostProcessor {

    private final AuditDefinitionRegistry registry;

    AuditDefinitionScanner(AuditDefinitionRegistry registry) {
        this.registry = registry;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        registry.scan(ClassUtils.getUserClass(bean));
        return bean;
    }
}
