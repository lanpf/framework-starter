# MethodAuditIT

测试源码见 [MethodAuditIT.java](../src/test/java/com/cloud/framework/starter/audit/actuator/test/MethodAuditIT.java)。从工程根目录运行

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am verify -Dit.test=MethodAuditIT
```

测试显式启用 `framework.audit.enabled=true`，为上下文提供可信主体、固定时钟和受控写入器。生产接入须从认证上下文读取主体，禁止照搬测试常量。

| 场景 | 手工观测及预期 |
| --- | --- |
| 正常发布 | 在 onlyEvent 断点检查唯一事件，主体 alice，类型 config.publish.SUCCESS，入参版本为 [1]，出参为 [1, 2]，token 已遮蔽 |
| Result 失败 | 输出只有公开错误码和消息，空关联标识省略 |
| 方法抛错 | 框架异常保留公开错误，未知异常使用内部错误，原异常实例返回给调用方 |
| 主体空白 | 业务列表未变更，仓库为空 |
| 完成或写入故障 | 在 BrokenWriter.record 和测试末尾检查 completion 指标一次、write 指标两次，同一窗口的两次写入异常只输出一次诊断，两个阶段共两条日志，日志无测试标记及原始异常，业务结果保持不变 |
| 缺少主体解析器或写入通道 | 上下文刷新失败 |
| 文本保护 | 检查主体、动作、关联标识、入参和失败消息已保护，调用方仍收到原消息 |
| 独立事务交接 | 在 shouldCommitProtectedHandoffIndependentlyAndDeduplicateByDeliveryId 中观察业务事务回滚，H2 交接表仍保留一条记录，重复交接后仍为一条 |
| 构造失败 | 输出提取失败保留已判定的 SUCCESS，条件求值失败时结果未知，两者均无 output |
| 双通道失败 | 主写入及交接均失败时原异常和返回值保持不变，handoff 指标逐次增加 |
| 严格接入 | 启用 handoff-required 且未提供 Bean 时启动失败 |
| 旧调用方迁移 | 检查具名请求参数、Result.data 字段、投递标识和已确认时零交接 |
| 严重错误 | 写入器抛出的 LinkageError 传播至调用方 |
| 接口声明 | 自定义条件命中 FAILURE，只提取 reason |

在本模块 `target/failsafe-reports/` 检查 14 项通过、零失败和跳过。内存仓库验证同步交接，不覆盖生产存储持久性、故障补写或日志采集系统。
