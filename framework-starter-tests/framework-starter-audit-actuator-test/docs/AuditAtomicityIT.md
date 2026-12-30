# AuditAtomicityIT

[测试源码](../src/test/java/com/cloud/framework/starter/audit/actuator/test/AuditAtomicityIT.java)通过 Spring 代理调用两种策略的审计方法。JDK 17 和 H2 即可运行，无需外部数据库。

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am verify -Dit.test=AuditAtomicityIT
```

应用示例在调用前用同一 JDBC 连接关闭自动提交，同一个写入器按 `record.policy()` 选择连接。强制写入共享业务连接，尽力写入使用独立连接。捕获强制故障后应用显式标记回滚，禁用抑制时按原业务异常回滚。完成后通过独立连接读取两张表。可在 execute 和 exercise 的查询处观察提交边界及行数。

| 场景 | 业务调用次数 | changes 行数 | history 行数 |
| --- | --- | --- | --- |
| 正常成功 | 1 | 1 | 1，操作 publish，结果 SUCCESS |
| 主体缺失 | 0 | 0 | 0 |
| 审计写入违反数据库约束 | 1 | 0 | 0 |
| 业务主动抛出异常 | 1 | 0 | 0，事务内曾写入 FAILURE，随后一起回滚 |
| 业务和写入同时失败 | 1 | 0 | 0，保留原异常，附加 100540 和数据库原因 |
| 业务异常禁用抑制且写入失败 | 1 | 0 | 0，无附加异常，按原异常回滚 |
| 外层捕获 100540 后进入提交分支 | 1 | 0 | 0，应用检查回滚标记 |
| 尽力写入违反数据库约束 | 1 | 1 | 0，独立连接写入失败 |
| 正常返回 Result.failure() | 1 | 1 | 1，操作 decline，结果 FAILURE |

另验关闭审计时发现强制声明导致启动失败。报告见本模块 target/failsafe-reports，预期 10 项通过。示例仅验证此应用边界。需要独立保留失败尝试的应用须额外验证其留痕机制。
