package com.cloud.framework.starter.audit.failure;

import com.cloud.framework.audit.AuditPolicy;

/** 一次审计故障。来源仅使用稳定的方法签名或写入器类型。 */
public record AuditFailure(AuditPolicy policy, Stage stage, String source, Throwable cause) {

    public AuditFailure(Stage stage, Throwable cause) {
        this(AuditPolicy.BEST_EFFORT, stage, "unknown", cause);
    }

    public enum Stage {
        /** 调用前身份提取、表达式求值或入参快照失败。 */
        BEFORE_INVOKE,
        /** 终态判定、出参快照或记录构造失败。 */
        AFTER_INVOKE,
        /** 写入确认失败。 */
        WRITE
    }
}
