# RabbitMQ Delayed 集成测试

本模块使用真实 RabbitMQ 验证二进制分层 TTL、DLX 延迟投递和同名路由键的双向隔离。

## 环境要求

- JDK 17 或更高版本。
- Maven 3.9 或更高版本。
- 可用的 Docker 运行环境。

Testcontainers 负责创建和销毁由[测试父 POM](../pom.xml) 中 `test.rabbitmq.image` 指定的 RabbitMQ management 容器。

## 自动执行

在 `framework-starter` 根目录执行：

```bash
mvn -Pintegration-tests verify -pl :framework-starter-message-rabbitmq-delayed-test -am
```

预期结果：

```text
Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
```

测试报告位于 `target/failsafe-reports/`。

## 测试文档

- [BinaryDelayedRabbitMqIT](docs/BinaryDelayedRabbitMqIT.md)
