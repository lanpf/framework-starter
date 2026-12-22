package com.cloud.framework.starter.audit.actuator.aa;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.cloud.framework.audit.Audit;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;

/** 方法 -> 定义。启动时由 {@link AuditDefinitionScanner} 预热并校验，运行期未命中则懒创建兜底。 */
@RequiredArgsConstructor
final class AuditDefinitionRegistry {

    private final AuditDefinitionFactory factory;
    private final Map<Method, AuditDefinition> definitions = new ConcurrentHashMap<>();

    AuditDefinition get(Method method) {
        return definitions.computeIfAbsent(method, factory::create);
    }

    void scan(Class<?> userClass) {
        if (userClass.getName().startsWith("org.springframework.")) {
            return;
        }
        Map<Method, Boolean> annotated = MethodIntrospector.selectMethods(userClass,
                (MethodIntrospector.MetadataLookup<Boolean>) method ->
                        AnnotatedElementUtils.hasAnnotation(method, Audit.class) ? Boolean.TRUE : null);
        annotated.keySet().forEach(this::get);
    }
}
