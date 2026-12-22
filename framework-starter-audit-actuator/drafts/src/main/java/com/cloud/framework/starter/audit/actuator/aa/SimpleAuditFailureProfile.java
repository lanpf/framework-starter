package com.cloud.framework.starter.audit.actuator.aa;

import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

final class SimpleAuditFailureProfile implements AuditFailureProfile {

    private final Predicate<Method> matcher;
    private final String failureWhen;
    private final List<Field> onFailure;
    private final UnaryOperator<Throwable> normalizer;

    SimpleAuditFailureProfile(Predicate<Method> matcher, String failureWhen,
                              List<Field> onFailure, UnaryOperator<Throwable> normalizer) {
        this.matcher = matcher;
        this.failureWhen = failureWhen;
        this.onFailure = List.copyOf(onFailure);
        this.normalizer = normalizer;
    }

    @Override
    public boolean supports(Method method) {
        return matcher.test(method);
    }

    @Override
    public String failureWhen() {
        return failureWhen;
    }

    @Override
    public List<Field> onFailure() {
        return onFailure;
    }

    @Override
    public Throwable normalize(Throwable throwable) {
        return normalizer.apply(throwable);
    }
}
