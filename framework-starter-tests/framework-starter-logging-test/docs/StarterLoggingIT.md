# StarterLoggingIT

在 JDK 17 下从工程根目录运行

```bash
mvn -Pintegration-tests -pl :framework-starter-logging-test -am verify -Dit.test=StarterLoggingIT
```

需要验证默认 Web 处理器、Noop 及 RabbitMQ 回调经过真实 60 秒间隔后的行为时，运行以下命令。该选项只扩展容量测试，常规回归无需等待一分钟。

```bash
mvn -Pintegration-tests -pl :framework-starter-logging-test -am verify -Dtest.web.sampling.realTime=true
```

测试在 INFO 级别用 Logback ListAppender 捕获 starter 输出。每个场景结束后卸载监听器。在 `detach()` 断点查看 `output.list`，核对以下结果。

| 场景 | 预期 |
| --- | --- |
| MVC 与 WebFlux 分别处理带原因链的技术异常和未知异常 | 先两条 WARN，再两条 ERROR，保留错误码 |
| MVC 与 WebFlux 各接收两次含不同诊断文本且无违规路径的约束异常 | 四次响应均为 HTTP 500、`100000`、稳定消息和空数据。每个处理器仅输出一条 ERROR，日志不含异常文本或原因链 |
| MVC 与 WebFlux 各用 12 个线程并发提交技术异常和未知异常，再改变错误码、异常类型、消息和原因链 | 每个实例首次各一条 WARN 和 ERROR，最终三条 WARN 和两条 ERROR。只有错误码或类型变化会产生新组合 |
| Logback 的 doAppend 抛出运行时异常，两端各重复调用两级日志 | 每实例每级只尝试一次，均返回 HTTP 500、标准消息、对应错误码和空数据 |
| 日志后端抛出 LinkageError | 两端两级均传播该错误 |
| 各处理器接收 65 种未知异常，再接收技术异常 | 每实例仅 64 条 ERROR，WARN 仍可首次输出 |
| 4 个 Netty NIO 事件循环各向同一 WebFlux 处理器提交技术异常和未知异常各 64 次 | 512 次均返回 HTTP 500、对应错误码（`100001` 或 `100000`）、标准消息和空数据，共一条 WARN 和一条 ERROR |
| 4 个 Netty 事件循环并发提交 64 个不同组合，再提交 1024 个陌生组合 | 前 64 个组合各输出一条 WARN，满额后没有新增 WARN，所有响应仍包含对应错误码和标准消息 |
| 各处理器依次接收 65 个不同错误码，再次提交首个错误码并提交两次同类未知异常 | 每个实例共 64 条 WARN 和一条 ERROR，满额拒绝新键且不提前淘汰旧键，全部响应正常转换 |
| 开启真实窗口验证后，在容量测试中等待 60 秒。两端各重复提交同类未知异常两次。MVC 再次提交第 65 个和第 1 个错误码各两次，WebFlux 由 4 个事件循环并发申请 64 个不同组合，再提交 1024 个陌生组合 | 每端新增一条 ERROR，MVC 新增两条 WARN。WebFlux 恢复全部 64 个名额，每个组合恰好一条 WARN，满额后继续抑制陌生组合 |
| 模拟 RabbitMQ 确认、连续 100 次否定确认和 100 次退回 | 成功确认无输出，失败共两条，退回保留 312 |
| 依次阻塞两种 Noop、否定确认和退回的第一条日志 | 每次在释放日志前验证第二次同类调用已经完成，共四条日志 |
| 开启真实窗口后，四个事件循环分别追加两条领域事件、三条集成事件、一次否定确认和一次退回。60 秒后各再触发一次 | 新摘要依次为 9、13、5、5 次，退回使用触发调用的 313 |
| 两种 Noop 分别处理两条事件，再各调用 100 次 | 窗口内共两条摘要，首次 count 为 2 |

检查格式化消息与 MDC 中没有测试标记 `private-test-marker`，且 ThrowableProxy 为空。在本模块 `target/failsafe-reports/` 的 StarterLoggingIT 报告确认 11 项全部通过。事件循环测试在真实 Netty 线程上直接调用处理器，验证共享采样和逐次响应，不测量延迟上限。测试不启动 HTTP 服务、broker 或生产日志采集链路。精确时间边界由 [framework 可控时钟测试](../../../../framework/framework-ratelimiter/src/test/java/com/cloud/framework/ratelimiter/local/RateLimiterBoundaryTest.java) 验证。
