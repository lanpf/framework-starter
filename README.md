# framework-starter

`framework-starter` 将 `framework-*` 契约适配到 Spring Boot 和具体技术栈，提供条件化、可替换、最小侵入的自动配置。接入边界见[交付范围](docs/SCOPE.md#交付范围)。

## 构建与验证

- 当前开发版本为 [0.7.0-SNAPSHOT](pom.xml)，使用 JDK 17 和 Maven。
- 本地联调时，先在相邻 [framework](../framework/README.md) 根目录执行 `mvn clean install`，再使用同一 Maven 本地仓库构建本工程。两个工程的版本管理入口需[保持同版本](docs/SCOPE.md#使用方依赖)。
- 构建并安装生产模块及版本管理 POM：`mvn install`
- 只运行单元测试：`mvn test`
- 检查生产与测试直接依赖、BOM、安装产物及 14 个独立消费工程，按[发布前检查](docs/TECH.md#发布前检查)执行。
- 集成测试位于 `framework-starter-tests` 下的测试子模块，不随常规 `verify` 重复执行；按需运行受影响场景，例如：

```bash
mvn -Pintegration-tests -pl :framework-starter-outbox-rabbitmq-test -am verify
```

常规 `mvn verify` 无需容器。选择测试子模块时，旧的 `-pl` 命令也需添加 `-Pintegration-tests`。本地完整回归使用 `python3 framework-starter-tests/verify_local_images.py`，优先复用兼容缓存并在验证通过后更新测试镜像版本。CI 按固定版本运行 `mvn -Pintegration-tests clean verify`。详见[测试镜像选择](docs/TECH.md#测试镜像选择)。

## 模块地图

| module | 职责 |
| --- | --- |
| [`framework-starter-dependencies`](docs/SCOPE.md#framework-starter-dependencies) | 服务工程统一引入的版本管理入口，聚合导入 `framework-starter-bom` |
| [`framework-starter-bom`](docs/SCOPE.md#framework-starter-bom) | starter module 版本约束，不承载运行时代码 |
| [`framework-starter-autoconfigure`](docs/SCOPE.md#framework-starter-autoconfigure) | 跨技术通用增强：默认 Clock、日期时间反序列化、JSR-310、namespace 解析、`AbstractKeyResolver` |
| [`framework-starter-id-cosid`](docs/SCOPE.md#framework-starter-id-cosid) | 存在 CosId `IdGeneratorProvider` 时装配 `LongIdGenerator` |
| [`framework-starter-lock-redis`](docs/SCOPE.md#framework-starter-lock-redis) | Redis 分布式锁装配，spring-integration / redisson 两种 provider |
| [`framework-starter-domain-eventstore`](docs/SCOPE.md#framework-starter-domain-eventstore) | 技术中立的领域事件存储信封、repository 契约与 default/noop 编排 |
| [`framework-starter-message`](docs/SCOPE.md#framework-starter-message) | 复合 `MessageConverter` 装配与注入 |
| [`framework-starter-message-rabbitmq`](docs/SCOPE.md#framework-starter-message-rabbitmq) | RabbitMQ 生产/消费可靠性、分区、延迟拓扑 |
| [`framework-starter-outbox`](docs/SCOPE.md#framework-starter-outbox) | 集成事件 outbox 信封、direct/reliable 模式与重试编排 |
| [`framework-starter-persistence-jpa`](docs/SCOPE.md#framework-starter-persistence-jpa) | Hibernate 表名前缀/后缀命名策略 |
| [`framework-starter-persistence-mybatisplus`](docs/SCOPE.md#framework-starter-persistence-mybatisplus) | 分页与动态表名拦截器装配 |
| [`framework-starter-scheduler-xxljob`](docs/SCOPE.md#framework-starter-scheduler-xxljob) | XXL-JOB executor 装配与校验 |
| [`framework-starter-webmvc`](docs/SCOPE.md#framework-starter-webmvc) | CORS、统一异常处理、App/Client/会话 Header 请求绑定 |
| [`framework-starter-webflux`](docs/SCOPE.md#framework-starter-webflux) | reactive Controller 的标准 RequestBody 上下文绑定、校验与异常翻译 |
| [`framework-starter-audit`](docs/SCOPE.md#framework-starter-audit) | 同步方法审计核心：定义扫描、解析 SPI、调用拦截与入参摘要校验 |
| [`framework-starter-audit-actuator`](docs/SCOPE.md#framework-starter-audit-actuator) | 独立的 Actuator 审计写入器，方法拦截需另选 audit |
| [`framework-starter-tests`](docs/SCOPE.md#集成测试工程) | 按能力或场景组织的集成测试子模块（audit-actuator、logging、lock-redis、message-rabbitmq-delayed、outbox-rabbitmq、outbox-jpa-rabbitmq） |

## 文档路由

- [工程职责与公开契约](docs/SCOPE.md)涵盖交付范围、使用方依赖、模块能力和保证边界。
- [技术设计与验证](docs/TECH.md)涵盖技术基线、自动配置、持久化设计、迁移与发布检查。
- [工程标准与任务路由](AGENTS.md)由 engineering-guidance-publisher 托管。
- 各集成测试场景文档位于对应测试子模块的 `docs/<测试类名>.md`。
- 纯技术适配工程，无 `docs/DOMAIN.md`。
