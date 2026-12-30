# Event Outbox RabbitMQ 集成测试

本模块使用真实 RabbitMQ 验证 direct integration-event outbox 的 publisher confirm、同一目的地下多分区键批次的路由与身份头、二进制正文和 AMQP 属性映射、末项转换失败时零投递、分区路由、顺序与并行消费以及 Single Active Consumer。

每个测试应用通过 `TestConsumerProperties` 绑定必填的 `test.consumer-id`，用于区分同一场景中的消费者。测试启动上下文时提供该值，无需额外配置。

## 环境要求

- JDK 17 或更高版本。
- Maven 3.9 或更高版本。
- 可用的 Docker 运行环境。

Testcontainers 负责创建和销毁由[测试父 POM](../pom.xml) 中 `test.rabbitmq.image` 指定的 RabbitMQ management 容器。一致性哈希场景会在容器内启用 `rabbitmq_consistent_hash_exchange` 插件。

## 自动执行

在 `framework-starter` 根目录执行：

```bash
mvn -Pintegration-tests verify -pl :framework-starter-outbox-rabbitmq-test -am
```

预期结果：

```text
Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
```

测试报告位于 `target/failsafe-reports/`。

## 测试文档

- [EventOutboxRabbitMqIT](docs/EventOutboxRabbitMqIT.md)
- [PartitionedEventOutboxRabbitMqIT](docs/PartitionedEventOutboxRabbitMqIT.md)
- [ConsistentHashPluginEventOutboxRabbitMqIT](docs/ConsistentHashPluginEventOutboxRabbitMqIT.md)
