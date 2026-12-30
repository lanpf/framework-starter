# AuditAutoConfigurationIT

[测试源码](../src/test/java/com/cloud/framework/starter/audit/actuator/test/AuditAutoConfigurationIT.java) 通过 Spring Boot 导入审计、Actuator 和任务执行自动配置，验证业务线程池与通用审计写入器的选择。需要 JDK 17、Maven 3.9，无需外部服务。

在工程根目录执行

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am verify -Dit.test=AuditAutoConfigurationIT
```

| 场景 | 观察点与预期 |
| --- | --- |
| Boot 默认线程池 | 注入的 Executor 是 applicationTaskExecutor，未指定执行器的异步方法在线程名前缀为 business- 的线程执行 |
| 应用自定义线程池 | 业务注入获得应用执行器，诊断执行器是独立实例 |
| 同名替换 | 自定义 auditFailureTaskExecutor 收到一次诊断任务 |
| 自定义诊断处理器 | 不创建默认诊断线程池，应用线程池仍存在 |
| 仅有专用子类型写入器 | 真实代理调用后 Actuator 内存仓库新增一条记录，专用写入器未收到记录 |
| 同时存在通用和专用写入器 | 只调用一次自定义通用写入器，默认写入器退让，仓库为空 |

检查本模块 `target/failsafe-reports/`，预期 6 项通过且无跳过。事务和存储保障由[原子性场景](AuditAtomicityIT.md)单独验证。
