package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.Audit;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.scope.ScopedObject;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;

/** 在常规单例初始化后扫描可预测的目标类型，不为扫描创建业务实例。 */
final class AuditDefinitionScanner implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(AuditDefinitionScanner.class);

    private final ConfigurableListableBeanFactory beans;
    private final AuditDefinitionFactory factory;
    private final AuditDefinitionRegistry registry;

    AuditDefinitionScanner(ConfigurableListableBeanFactory beans, AuditDefinitionFactory factory,
            AuditDefinitionRegistry registry) {
        this.beans = beans;
        this.factory = factory;
        this.registry = registry;
    }

    @Override
    public void afterSingletonsInstantiated() {
        Map<Class<?>, Map<Method, AuditDefinition>> index = new HashMap<>();
        Set<Class<?>> scanned = new HashSet<>();
        Set<String> visited = new HashSet<>();
        for (String candidate : beans.getBeanNamesForType(Object.class, true, false)) {
            // 延迟创建的作用域代理可能只能预测内部目标类型，统一使用对外名称报告错误。
            String name = ScopedProxyUtils.isScopedTarget(candidate)
                    ? ScopedProxyUtils.getOriginalBeanName(candidate) : candidate;
            if (!visited.add(name)) {
                continue;
            }
            Class<?> target = resolveTarget(name);
            if (target == null || !scanned.add(target)) {
                continue;
            }
            try {
                Map<Method, AuditDefinition> methods = scan(target);
                if (!methods.isEmpty()) {
                    index.put(target, methods);
                }
            } catch (RuntimeException | LinkageError failure) {
                throw new BeanInitializationException("Failed to process @Audit on bean '" + name
                        + "' (" + target.getName() + "): " + failure.getMessage(), failure);
            }
        }
        registry.publish(index);
    }

    private Class<?> resolveTarget(String name) {
        String scopedName = ScopedProxyUtils.getTargetBeanName(name);
        String lookup = beans.containsBeanDefinition(scopedName) ? scopedName : name;
        Class<?> type = null;
        try {
            type = targetClass(lookup);
            if (type != null && ScopedObject.class.isAssignableFrom(type) && lookup.equals(name)) {
                lookup = scopedName;
                type = targetClass(lookup);
            }
            if (type != null) {
                return ClassUtils.getUserClass(type);
            }
        } catch (RuntimeException | LinkageError failure) {
            checkUnresolved(name, lookup, type, failure);
            return null;
        }
        checkUnresolved(name, lookup, null, null);
        return null;
    }

    private void checkUnresolved(String name, String lookup, Class<?> knownType, Throwable failure) {
        if (knownType == null && beans.containsBeanDefinition(lookup)) {
            knownType = beans.getBeanDefinition(lookup).getResolvableType().resolve();
        }
        if (knownType != null && !annotatedMethods(knownType).isEmpty()) {
            throw new BeanInitializationException("Cannot resolve @Audit target for bean '" + name
                    + "' (" + knownType.getName() + ")", failure);
        }
        log.debug("Cannot resolve audit target. type={}", failure == null ? "unknown" : failure.getClass().getName());
    }

    private Class<?> targetClass(String name) {
        Object singleton = beans.getSingleton(name);
        if (singleton != null && !(singleton instanceof FactoryBean<?>)) {
            return AopProxyUtils.ultimateTargetClass(singleton);
        }
        // 沿用 Spring 的原始目标类型元数据，回退时禁止为预测类型而初始化 FactoryBean。
        if (beans.containsBeanDefinition(name)) {
            Object original = beans.getMergedBeanDefinition(name)
                    .getAttribute(AutoProxyUtils.ORIGINAL_TARGET_CLASS_ATTRIBUTE);
            if (original instanceof Class<?> target) {
                return target;
            }
        }
        return beans.getType(name, false);
    }

    private Map<Method, AuditDefinition> scan(Class<?> target) {
        Map<Method, AuditDefinition> entries = new HashMap<>();
        annotatedMethods(target).forEach((method, audit) ->
                entries.put(method, factory.create(target, method, audit)));
        return entries;
    }

    private static Map<Method, Audit> annotatedMethods(Class<?> target) {
        return MethodIntrospector.selectMethods(target,
                (MethodIntrospector.MetadataLookup<Audit>) method ->
                        AnnotatedElementUtils.findMergedAnnotation(method, Audit.class));
    }
}
