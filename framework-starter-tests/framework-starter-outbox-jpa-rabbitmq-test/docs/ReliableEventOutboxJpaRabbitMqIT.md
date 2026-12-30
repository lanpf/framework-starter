# ReliableEventOutboxJpaRabbitMqIT

## 测试目标

本模块验证 integration event 在以下组合下完成可靠存储、发布和分区消费：

- `IntegrationEventOutbox` 使用 `reliable` 模式。
- outbox persistence port 使用 Spring Data JPA 实现，测试数据库为 H2。
- `PartitionedOperations` 由 RabbitMQ 分区模板实现，单条发布必须等待确认。
- 使用 `framework.rabbitmq.producer.reliability-mode=publisher-confirm`。
- `shouldRejectUnconfirmedReliablePortEvenWithLazyInitialization` 移除发送确认配置并开启全局延迟初始化，验证 reliable 默认发布器仍在启动阶段拒绝不满足确认契约的模板。
- 同一分区队列注册两个消费者时，仅有一个 active consumer 消费该分区的消息。

测试入口为：

```text
src/test/java/com/cloud/framework/starter/outbox/jpa/rabbitmq/test/
└── ReliableEventOutboxJpaRabbitMqIT.java
```

## 测试结构

`framework-starter-outbox` 定义通用 outbox 信封和 persistence port，不提供绑定具体数据库技术的 repository 实现。本测试在测试模块内提供最小 JPA 适配：

```text
persistence/
├── IntegrationEventOutboxJpaRepository.java
└── IntegrationEventOutboxJpaPersistenceRepository.java
```

其中：

- `IntegrationEventOutboxJpaRepository` 继承 Spring Data JPA 的 `JpaRepository`。
- 可靠 Outbox 在追加时创建待发布信封。测试模块使用 `IntegrationEventOutboxJpaMapStructMapper` 双向映射实体和信封，原样保留 JSON 和认领令牌。MapStruct 及共享 `MapStructConfig` 由测试适配器直接声明依赖。
- `IntegrationEventOutboxJpaPersistenceRepository` 实现 `IntegrationEventOutboxRepository` 并通过聚合查询准备认领元数据。
- `JpaOutboxTestAutoConfiguration` 负责实体扫描、JPA repository 扫描和 persistence port 装配。
- 每个 Spring 上下文使用独立的 H2 内存数据库，避免两个测试消费者共享应用内数据库状态。
- RabbitMQ 由 Testcontainers 创建，两个 Spring 上下文连接同一个真实 broker。

测试还提供 `PausableAsyncTaskExecutor`。它先接收但不立即执行 outbox signal 任务，使测试可以稳定观察“事务已提交、记录仍为 `PENDING`、消息尚未发送”的中间状态；调用 `releaseAll()` 后才继续执行 publisher。

## 环境要求

- JDK 17 或更高版本。
- Maven 3.9 或更高版本。
- Docker Desktop、OrbStack 或其它兼容 Docker API 的容器运行环境。
- Docker daemon 已启动，并且当前用户能够执行 `docker info`。

H2 随测试依赖启动，不需要本机安装数据库；RabbitMQ 由 Testcontainers 自动创建和销毁。

## 自动执行

在 `framework-starter` 根目录执行：

```bash
mvn -Pintegration-tests verify -pl :framework-starter-outbox-jpa-rabbitmq-test -am
```

其中：

- `verify` 触发 Maven Failsafe 执行 `*IT`。
- `-pl` 选择当前测试子模块。
- `-am` 同时构建测试依赖的 framework starter 模块。

测试报告位于：

```text
framework-starter-tests/framework-starter-outbox-jpa-rabbitmq-test/
└── target/failsafe-reports/
    ├── com.cloud.framework.starter.outbox.jpa.rabbitmq.test.ReliableEventOutboxJpaRabbitMqIT.txt
    └── TEST-com.cloud.framework.starter.outbox.jpa.rabbitmq.test.ReliableEventOutboxJpaRabbitMqIT.xml
```

预期结果为：

```text
Tests run: 13, Failures: 0, Errors: 0, Skipped: 0
```

`mvn test` 不执行当前 `*IT`，完整验证必须使用 `mvn -Pintegration-tests verify`。

## 手动操作

当前场景由测试代码统一管理 H2、RabbitMQ、生产者和两个消费者。人工验证建议 Debug `ReliableEventOutboxJpaRabbitMqIT`，直接观察同一条自动测试链路。

### 1. 设置断点

在测试方法 `shouldPersistReliableOutboxWithJpaAndPublishToOneActiveConsumerWithConfirm` 中设置两个断点：

1. `assertPendingBatch(jpaRepository, events)` 执行完成之后、`taskExecutor.releaseAll()` 执行之前。
2. 消费和 `PUBLISHED` 状态的 Awaitility 断言执行完成之后。

### 2. Debug 测试

从 IDE 以 JUnit Debug 方式运行 `ReliableEventOutboxJpaRabbitMqIT`。测试会依次：

1. 启动 RabbitMQ 容器。
2. 启动带有独立 H2 数据库的 `consumer-1` Spring 上下文。
3. 启动带有另一个独立 H2 数据库的 `consumer-2` Spring 上下文。
4. 等待相同分区队列上注册两个 RabbitMQ consumer。
5. 在 JPA 事务中向 reliable outbox 追加 20 个事件。
6. 提交事务，并将 after-commit signal 暂存在 `PausableAsyncTaskExecutor`。

### 3. 观察 PENDING 状态

测试停在第一个断点时，在 IDE Evaluate Expression 中查看：

```java
jpaRepository.findByBatchIdOrderByBatchSequenceAsc("event-0")
taskExecutor.pendingTaskCount()
CONSUMPTION_PROBE.invocationCount()
```

预期观察到：

- JPA 查询返回 20 条 outbox 记录。
- 所有记录的 `batchId` 都是 `event-0`。
- `batchSequence` 依次为 `0` 到 `19`。
- 所有记录状态为 `PENDING`。
- `retryCount` 为 `0`，`publishedAt` 为 `null`。
- 每条记录均保存原始 JSON，待发布时 claimToken 为空。
- `taskExecutor.pendingTaskCount()` 为 `1`，表示 after-commit signal 已产生但尚未执行。
- `CONSUMPTION_PROBE.invocationCount()` 为 `0`，表示消费者尚未收到消息。
- RabbitMQ 分区队列的 message count 为 `0`，表示 publisher 尚未运行。

这些观察共同证明 outbox 记录先在事务中持久化并提交，MQ 发布没有先于数据库提交发生。

### 4. 查看 RabbitMQ 消费者

仍停在第一个断点时执行：

```bash
docker ps --format '{{.Image}} {{.Names}}' | grep '^rabbitmq:'
docker port <container-id> 15672/tcp
```

使用映射端口打开 RabbitMQ Management：

```text
http://localhost:<mapped-port>
```

默认用户名和密码均为 `guest`。进入队列：

```text
partitioned_queue.reliable-event-outbox-test.0
```

应观察到：

- 队列参数包含 `x-single-active-consumer = true`。
- consumer 数量为 `2`。
- consumer 明细中一个处于 active 状态，另一个等待接管。
- 对应 exchange 为 `partitioned_exchange.reliable-event-outbox-test`。

这一步用于证明两个消费者均已连接，并排除第二个消费者未成功启动造成的假阳性。

### 5. 释放 signal 并观察结果

继续执行 `taskExecutor.releaseAll()`。该操作会让异步任务执行：

```text
IntegrationEventOutboxSignalListener
  -> IntegrationEventOutboxPublisher.publish(batchId)
  -> JPA claim: PENDING -> PUBLISHING
  -> OutboxEnvelopeValidator.validateClaimedBatch 校验整批身份和 JSON
  -> 核对剩余租约和任务预算，逐条发送并等待确认
  -> PartitionedOperations.convertAndSend (payloadSupplier 提取原始 JSON 字节)
  -> RabbitTemplate.send
  -> RabbitMQ publisher confirm，成功后才能开始下一条
  -> 整批确认后按原令牌提交 JPA update: PUBLISHING -> PUBLISHED
```

测试停在第二个断点时，查看：

```java
jpaRepository.findByBatchIdOrderByBatchSequenceAsc("event-0")
CONSUMPTION_PROBE.invocationCount()
CONSUMPTION_PROBE.eventIds()
CONSUMPTION_PROBE.consumerIds()
CONSUMPTION_PROBE.countByConsumer()
```

预期观察到：

- 20 条 JPA 记录全部变为 `PUBLISHED`。
- 20 条记录的 `publishedAt` 均已赋值。
- 消费调用次数为 `20`。
- 消费记录包含 `event-0` 到 `event-19`，没有观察到重复或遗漏。
- `consumerIds` 只包含 `consumer-1` 或 `consumer-2` 中的一个。
- 唯一消费者的消费数量为 `20`。

继续运行后，两个 Spring 上下文、H2 数据源和 RabbitMQ 容器会被自动关闭。

## 用例判定依据

在 `shouldPublishEntireBatchOnlyAfterIdentityIsRepaired` 中，两条消息使用同一聚合类型和不同聚合 ID。为第二条消息增加包含中文、空白和 1.00 的扩展字段，再令载荷 ID 与信封不一致，调用 `publishForRecovery`，断言 `100500 ENVELOPE_INVALID`，队列为空。再次通过补偿入口投递，检查队列仍为空、累计重试两次。修复测试数据后再次补偿，按顺序读取 first、second 两条消息，核对事件类型、聚合 ID、原载荷及纳秒级时间。

在 shouldSkipInconsistentBatchesBeforePagingAndResumeAfterRepair 中，将每页上限设为 1。观察混合状态、重试次数冲突和分裂令牌的三批记录保持原状，正常待发布批次先发出，正常过期批次成功回收，inconsistent_batch 计数增加。修复重试次数后再次扫描，最终仅收到三个正常批次共六条事件。

在 EventObservations.onStop 检查发送和接收的事件摘要集合一致，聚合 ID 和交换机也仅出现摘要。通过 SimpleMeterRegistry 核对溢出拒绝的 ACK 与 NACK、解绑后的退回、Outbox 操作计数、扫描耗时和心跳。通过数据库核对 Broker 恢复后第一次扫描剩一个批次，后续扫描发布全部批次。降低重试上限时隔离一次，失败批次数为一。仅测试代码调用 Channel.messageCount 检查 Broker 实际队列深度。分类重试场景的死信从 2 条降到 0 条。中断重投场景拒绝后死信队列有 1 条、普通队列为 0，回放确认后两者均为 0。测试处理器通过 Spring AMQP 的发送和接收上下文传递测试头，验证四次传播、四次发布和确认等待、八次监听器作用域及六次失败。溢出拒绝时发布和确认观测均记录错误。未接入外部追踪或指标后端。

### 自动配置与持久化实现

测试首先断言实际 Bean 类型：

```text
IntegrationEventOutbox -> ReliableIntegrationEventOutbox
PartitionedOperations -> PartitionedRabbitTemplate (publisher-confirm)
IntegrationEventOutboxRepository -> IntegrationEventOutboxJpaPersistenceRepository
```

这证明配置选择的是 reliable outbox、分区 publisher 和 JPA persistence adapter，而不是 direct、no-op 或其它存储实现。

### 先存储、后发布

`appendAll` 在 `TransactionTemplate` 管理的 JPA 事务中执行。Reliable outbox 只有在事务提交后才发布 signal；可控执行器暂停 signal 任务后，测试观察到：

```text
数据库：20 条 PENDING
signal：1 个待执行任务
RabbitMQ：0 条待消费消息
消费者：0 次调用
```

因此可以判定 outbox 数据已提交，而 MQ 发布尚未发生。

### Publisher Confirm 与状态完成

在 `shouldPublishEntireBatchOnlyAfterIdentityIsRepaired` 中核对数据库与 Broker 正文字节、内容类型、UTF-8 编码、分区键和 Java 类型头缺失。在 `shouldReplayConfirmedPrefixAfterMandatoryReturnAndApplyEachEventOnce` 中逐条比较首次投递及重试消息与数据库原文。

释放 signal 后，分区发布器按顺序逐条等待 broker confirm。遇到 NACK、returned message 或 confirm 超时会停止后续发送并抛出异常，整批不会标记为 `PUBLISHED`。先前已确认的事件可能在重试时再次投递。

最终同时观察到 20 条记录全部为 `PUBLISHED`、`publishedAt` 非空且消费者收到全部事件，可以判定本次正向发布获得 broker ACK 并完成 outbox 状态更新。

### Single Active Consumer

发送前 RabbitMQ 报告同一个队列存在两个 consumer；发送后探针只记录到一个 consumerId，且该 consumerId 对应 20 次调用。第二个 Spring 上下文仍处于 active 状态。

因此可以判定不是“仅启动了一个消费者”，而是 RabbitMQ 的 Single Active Consumer 机制只让一个消费者处理该分区的全部消息。

## 事务与恢复回归

- `shouldRollBackWithoutDispatchAndRecoverCommittedBatchWithoutSignal` 在事务内确认记录可见、执行器尚未收到任务。回滚后检查零记录和零任务。重新提交后暂停 signal，模拟过期认领，重复扫描并检查数据库终态和实际消费数量。
- `shouldFenceConcurrentClaimsAndRollBackPartialUpdates` 使用错误行数触发整批回滚，再由两个线程同时认领同一批次。固定时间下重新认领后，旧令牌的成功、失败及过期回收均应影响零行。
- `shouldPersistOnlySafeFailureReasonsAndStopAtTheRetryLimit` 使用主动抛错的发布端口和真实 JPA 事务。第二次失败后检查整批 `FAILED`、次数、失败时间、清空的令牌和固定失败摘要。再次触发不得调用发布端口。

手工核对时在 JPA 适配器的 `verifyBatch` 方法检查命中行数，在独立事务提交后检查 `claimToken`、`retryCount`、`lastError` 和 `status`。冲突返回零行，部分命中抛错后没有已提交的部分状态。

## 故障演练与边界验证

沿用上面的 Maven 命令。所有停服、解绑及溢出操作只对测试创建的 RabbitMQ 容器执行。自动恢复 broker 和绑定。手工观测时在对应方法断点查看数据库行、通道消息和确认结果。

| 测试方法 | 注入与预期 |
| --- | --- |
| `shouldDrainCommittedBacklogAfterBrokerRestarts` | 停止 broker 应用后分别提交三批，释放 signal。观察三批均为 PENDING、SIGNAL_FAILED、无令牌。恢复 broker 后每次最多两批，重复扫描后共三次消费，所有记录 PUBLISHED。 |
| `shouldReplayConfirmedPrefixAfterMandatoryReturnAndApplyEachEventOnce` | 首条确认后解绑，第二条收到真实 312 退回。恢复绑定后重放，读取首条和完整的 20 条有序消息。去重主键与计数在同一 H2 事务内提交，21 次投递只产生 20 次效果。 |
| `shouldSurfaceBrokerNackWhenAQueueRejectsOverflow` | 容量为 1 的持久队列（测试结束后删除）拒绝溢出，第二次发送获得否定确认，队列只保留一条。 |
| `shouldRetryClassifiedListenerFailuresThenDeadLetterAndContinue` | 真实监听器按异常原因分类，短暂故障第三次成功，持续故障三次耗尽，永久错误只执行一次，后续消息正常消费。固定退避 80 ms，逐次断言至少 70 ms。核对两条死信的事件 ID 和 x-death，逐条 ACK。 |
| `shouldRedeliverUnackedEventThenDeadLetterAndReplayWithOriginalIdentity` | 未 ACK 关闭消费通道，检查 redeliver。拒绝且不重排，验证死信 x-death。确认回放后 ACK，校验原始事件 ID、载荷及空队列。 |
| `shouldQuarantinePendingBatchAfterRetryLimitIsLowered` | 已重试一次后上限从 3 降为 1，重复扫描后全批 FAILED、RETRY_LIMIT_REACHED，次数保持 1，无消费。 |
| `shouldStopOversizedBatchWithoutSplittingTheAggregate` | 写入 20 条后降为每批 1 条，新批超限被拒绝，存量整批 FAILED、BATCH_TOO_LARGE，次数保持 0，无消费。 |

## 当前边界

本用例不覆盖：

- active consumer 下线后的 standby consumer 接管。
- 真实 broker 的确认超时。
- signal 多轮退避及外部调度器触发。
- 各业务应用的异常清单、生产退避参数和人工处置流程。
- 跨批次的全局消费顺序。
- 服务业务数据和 outbox 数据处于同一事务的具体服务场景；本测试只建立 outbox 自身的 JPA 事务。
- 多 JVM 或多容器部署；当前两个消费者来自同一 JVM 中的两个独立 Spring 上下文。
