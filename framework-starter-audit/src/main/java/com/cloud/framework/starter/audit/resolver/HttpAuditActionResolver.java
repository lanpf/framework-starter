package com.cloud.framework.starter.audit.resolver;

import java.lang.reflect.Method;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.RequestMapping;

public final class HttpAuditActionResolver implements AuditActionResolver {
    @Override
    public String resolve(Method method, Class<?> targetType, Object[] arguments) {
        if (!AnnotatedElementUtils.hasAnnotation(targetType, Controller.class)) {
            return null;
        }
        RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
        String name = mapping == null ? null : mapping.name();
        return StringUtils.hasText(name) ? name : null;
    }
}
