# 同步方法审计集成测试

在工程根目录用 JDK 17 和 Maven 3.9 执行

```bash
mvn -Pintegration-tests -pl :framework-starter-audit-actuator-test -am verify
```

测试运行 Spring AOP、Actuator 内存仓库、H2 独立事务交接、Micrometer 和 Logback，无需 Docker。预期 [MethodAuditIT](docs/MethodAuditIT.md) 的 14 项全部通过，报告见本模块 `target/failsafe-reports/`。
