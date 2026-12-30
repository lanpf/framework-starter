# AuditResolutionIT

[测试源码](../src/test/java/com/cloud/framework/starter/audit/actuator/test/AuditResolutionIT.java) 使用真实 Spring 代理和内存写入器，核对运行期目标类型、故障传播及业务调用次数。使用 JDK 17 和 Maven 3.9，无需外部服务。

在工程根目录执行

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am verify -Dit.test=AuditResolutionIT
```

| 场景 | 观察点及预期 |
| --- | --- |
| 懒加载接口 Bean | JDK 与 CGLIB 代理均不提前创建目标。首次调用采用实现类的 REQUIRED 和 actual 动作，第二次复用定义，两次调用均写入 |
| 并发首次调用懒加载 Bean | JDK 和 CGLIB 代理各由 8 个线程同时首次调用。每组共享同一具体定义、记录 8 条 actual 动作与 REQUIRED 策略，无故障诊断 |
| 同轮编译失败及恢复 | JDK 和 CGLIB 代理分别覆盖两种审计策略。两个重叠请求只编译一次，分别报告 BEFORE_INVOKE 和同一原因。尽力策略执行业务两次，强制策略两次返回 100540 且业务执行零次。后两次调用只补编译一次并分别写入 |
| FactoryBean 产品 | 具体类沿用接口的 contract 动作，写入一条记录 |
| 无效的延迟声明 | 两次 BEFORE_INVOKE 诊断，尽力执行一次，强制抛 100540，未写入 |
| 初始化期间调用 | 索引发布前按声明策略处理，发布后强制调用成功写入 |
| 同一异常实例 | 保留原业务异常和 WRITE 诊断，附加一条 cause 为空的 100540 |

检查本模块 `target/failsafe-reports/`，预期 7 项通过，无跳过。真实持久化边界见 [AuditAtomicityIT](AuditAtomicityIT.md)。
