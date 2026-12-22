package com.cloud.framework.starter.audit.actuator;


import com.cloud.framework.starter.audit.actuator.aa.AuditPrincipalResolver;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;

/** 仅在 classpath 有 Spring Security 时注册。 */
final class SecurityPrincipalResolver implements AuditPrincipalResolver {

    @Override
    public String resolve() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && StringUtils.hasText(authentication.getName())
                ? authentication.getName()
                : "anonymous";
    }
}
