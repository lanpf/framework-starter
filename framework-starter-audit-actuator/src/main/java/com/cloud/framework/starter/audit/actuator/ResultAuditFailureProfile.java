package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.core.response.Result;
import java.lang.reflect.Method;
import java.util.List;

final class ResultAuditFailureProfile implements AuditFailureProfile {

    @Override
    public boolean supports(Method method) {
        return Result.class.isAssignableFrom(method.getReturnType());
    }

    @Override
    public String returnFailureWhen() {
        return "!success";
    }

    @Override
    public List<Field> onReturnFailure() {
        return List.of(new Field("errorCode", "code"), new Field("errorMessage", "message"));
    }
}
