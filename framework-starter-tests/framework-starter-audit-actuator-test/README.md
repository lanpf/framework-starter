# 同步方法审计集成测试

在工程根目录用 JDK 17 和 Maven 3.9 执行

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am verify
```

测试运行 Spring AOP、Actuator 内存仓库、Micrometer 简单注册表、H2 内存数据库、MockMvc、WebTestClient 和 Logback，无需 Docker。预期 [MethodAuditIT](docs/MethodAuditIT.md) 的 25 项、[AuditAtomicityIT](docs/AuditAtomicityIT.md) 的 10 项、[AuditDiagnosticsIT](docs/AuditDiagnosticsIT.md) 的 13 项、[AuditAutoConfigurationIT](docs/AuditAutoConfigurationIT.md) 的 5 项及 [AuditResolutionIT](docs/AuditResolutionIT.md) 的 8 项全部通过，报告见本模块 `target/failsafe-reports/`。

[真实 60 秒限频探针](docs/AuditDiagnosticsIT.md#真实间隔复验)单独运行。
