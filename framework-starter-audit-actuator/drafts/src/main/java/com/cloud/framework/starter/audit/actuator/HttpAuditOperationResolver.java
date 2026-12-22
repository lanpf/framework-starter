package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.AuditOperationResolver;
import java.lang.reflect.Method;
import java.util.Optional;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.RequestMapping;

public final class HttpAuditOperationResolver implements AuditOperationResolver {
    @Override
    public Optional<String> resolve(Method method, Class<?> targetType) {
        if (!AnnotatedElementUtils.hasAnnotation(targetType, Controller.class)) {
            return Optional.empty();
        }
        RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
        return Optional.ofNullable(mapping).map(RequestMapping::name).filter(StringUtils::hasText);
    }
}
