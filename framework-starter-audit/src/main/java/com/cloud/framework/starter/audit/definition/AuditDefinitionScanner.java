package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.kernel.error.FrameworkException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@Slf4j
@RequiredArgsConstructor
public final class AuditDefinitionScanner implements SmartInitializingSingleton {

    private final ConfigurableListableBeanFactory beanFactory;
    private final AuditDefinitionFactory definitionFactory;
    private final AuditDefinitionRegistry definitionRegistry;

    @Override
    public void afterSingletonsInstantiated() {
        Map<Class<?>, Map<Method, AuditDefinition>> index = new HashMap<>();
        new Targets(beanFactory, false).visit(target -> {
            Map<Method, AuditDefinition> methods = scan(target);
            if (!methods.isEmpty()) {
                index.put(target, methods);
            }
        });
        definitionRegistry.register(index);
    }

    /** 关闭审计时只检查强制声明，不编译表达式也不创建写入器。 */
    public static void checkDisabled(ConfigurableListableBeanFactory beans) {
        new Targets(beans, true).visit(target -> annotatedMethods(target).forEach((method, audit) -> {
            if (audit.policy() == AuditPolicy.REQUIRED) {
                throw FrameworkException.configurationInvalid("Required audit is disabled for " + method);
            }
        }));
    }

    private record Targets(ConfigurableListableBeanFactory beanFactory, boolean requiredOnly) {
        void visit(Consumer<Class<?>> inspect) {
            Set<Class<?>> scanned = new HashSet<>();
            Set<String> visited = new HashSet<>();
            for (String candidate : beanFactory.getBeanNamesForType(Object.class, true, false)) {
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
                    inspect.accept(target);
                } catch (RuntimeException | LinkageError failure) {
                    throw new BeanInitializationException("Failed to process @Audit on bean '" + name
                            + "' (" + target.getName() + "): " + failure.getMessage(), failure);
                }
            }
        }

        private Class<?> resolveTarget(String name) {
            String scopedName = ScopedProxyUtils.getTargetBeanName(name);
            String lookup = beanFactory.containsBeanDefinition(scopedName) ? scopedName : name;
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
            if (knownType == null && beanFactory.containsBeanDefinition(lookup)) {
                knownType = beanFactory.getBeanDefinition(lookup).getResolvableType().resolve();
            }
            if (knownType != null && annotatedMethods(knownType).values().stream()
                    .anyMatch(audit -> !requiredOnly || audit.policy() == AuditPolicy.REQUIRED)) {
                throw new BeanInitializationException("Cannot resolve @Audit target for bean '" + name
                        + "' (" + knownType.getName() + ")", failure);
            }
            log.debug("Cannot resolve audit target. type={}", failure == null ? "unknown" : failure.getClass().getName());
        }

        private Class<?> targetClass(String name) {
            Object singleton = beanFactory.getSingleton(name);
            if (singleton != null && !(singleton instanceof FactoryBean<?>)) {
                return AopProxyUtils.ultimateTargetClass(singleton);
            }
            // 沿用 Spring 的原始目标类型元数据，回退时禁止为预测类型而初始化 FactoryBean。
            if (beanFactory.containsBeanDefinition(name)) {
                Object original = beanFactory.getMergedBeanDefinition(name)
                        .getAttribute(AutoProxyUtils.ORIGINAL_TARGET_CLASS_ATTRIBUTE);
                if (original instanceof Class<?> target) {
                    return target;
                }
            }
            return beanFactory.getType(name, false);
        }
    }

    private Map<Method, AuditDefinition> scan(Class<?> target) {
        Map<Method, AuditDefinition> entries = new HashMap<>();
        Map<Method, Audit> declarations = annotatedMethods(target);
        if (!declarations.isEmpty() && (target.isInterface() || Modifier.isAbstract(target.getModifiers()))) {
            throw FrameworkException.configurationInvalid(
                    "An @Audit declaration requires a concrete target type at startup: " + target.getName());
        }
        declarations.forEach((method, audit) ->
                entries.put(method, definitionFactory.create(target, method, audit)));
        return entries;
    }

    private static Map<Method, Audit> annotatedMethods(Class<?> target) {
        return MethodIntrospector.selectMethods(target,
                (MethodIntrospector.MetadataLookup<Audit>) method ->
                        AnnotatedElementUtils.findMergedAnnotation(method, Audit.class));
    }
}
