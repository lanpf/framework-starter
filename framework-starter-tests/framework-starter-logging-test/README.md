# Starter 日志集成测试

使用 JDK 17、Maven 3.9 和测试模块内的 Logback 配置，无需 Docker。在工程根目录执行

```bash
mvn -Pintegration-tests -pl :framework-starter-logging-test -am verify
```

预期 3 项通过，无失败、错误或跳过。报告位于本模块的 `target/failsafe-reports/`。场景和手工检查见 [StarterLoggingIT](docs/StarterLoggingIT.md)。
