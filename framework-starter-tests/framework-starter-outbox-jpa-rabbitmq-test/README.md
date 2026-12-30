# Reliable Outbox JPA RabbitMQ 集成测试

本模块使用 H2 和真实 RabbitMQ，验证可靠 Outbox 的事务提交与回滚、并发认领、过期恢复、重试上限调整、异常批次隔离与修复、超大批次、整批消息身份校验、原始 JSON 字节一致性、无 Java 类型头消费、停服恢复、消费中断、监听器分类重试与退避、死信回放、重复投递去重、publisher confirm 与 Single Active Consumer。

每个测试应用通过 `TestConsumerProperties` 绑定必填的 `test.consumer-id`，用于区分同一场景中的消费者。测试启动上下文时提供该值，无需额外配置。

## 环境要求

- JDK 17 或更高版本。
- Maven 3.9 或更高版本。
- 可用的 Docker 运行环境。

H2 随测试依赖启动，RabbitMQ 由 Testcontainers 创建并销毁。测试须能在该容器内执行 rabbitmqctl，禁止指向共享 broker。

## 自动执行

在 `framework-starter` 根目录执行：

```bash
mvn -Pintegration-tests verify -pl :framework-starter-outbox-jpa-rabbitmq-test -am
```

预期结果：

```text
Tests run: 13, Failures: 0, Errors: 0, Skipped: 0
```

测试报告位于 `target/failsafe-reports/`。

## 测试文档

- [ReliableEventOutboxJpaRabbitMqIT](docs/ReliableEventOutboxJpaRabbitMqIT.md)
