package com.cloud.framework.starter.audit.invocation;

import java.util.Map;

/** 将声明字段冻结为独立、语法有效且仅含一个根对象的 JSON 文本。实现方负责完整合法性。保留显式 null，无字段时返回 {}，失败时抛出异常。 */
@FunctionalInterface
public interface AuditSnapshotter {

    String snapshot(Map<String, Object> values);
}
