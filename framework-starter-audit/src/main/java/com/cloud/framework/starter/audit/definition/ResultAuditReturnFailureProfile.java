package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.core.response.BaseResult;
import java.lang.reflect.Method;
import java.util.List;

public final class ResultAuditReturnFailureProfile implements AuditReturnFailureProfile {

    @Override
    public int getOrder() {
        return 100;
    }

    @Override
    public boolean supports(Method method) {
        return BaseResult.class.isAssignableFrom(method.getReturnType());
    }

    @Override
    public String returnFailureWhen() {
        return "!success";
    }

    @Override
    public List<Field> onReturnFailure() {
        return List.of(
                new Field(AuditReturnFailureProfile.ERROR_CODE, "code"),
                new Field(AuditReturnFailureProfile.ERROR_MESSAGE, "message")
        );
    }
}
