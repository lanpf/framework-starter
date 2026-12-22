# StarterLoggingIT

在 JDK 17 下从工程根目录运行

```bash
mvn -Pintegration-tests -pl :framework-starter-logging-test -am verify -Dit.test=StarterLoggingIT
```

测试在 INFO 级别用 Logback ListAppender 捕获 starter 输出。每个场景结束后卸载监听器。在 `detach()` 断点查看 `output.list`，核对以下结果。

| 场景 | 预期 |
| --- | --- |
| MVC 与 WebFlux 分别处理带原因链的技术异常和未知异常 | 先两条 WARN，再两条 ERROR，保留错误码 |
| 模拟 RabbitMQ 确认、连续 100 次否定确认和 100 次退回 | 成功确认无输出，失败共两条，退回保留 312 |
| 两种 Noop 分别处理两条事件，再各调用 100 次 | 窗口内共两条摘要，首次 count 为 2 |

检查格式化消息与 MDC 中没有测试标记 `private-test-marker`，且 ThrowableProxy 为空。在本模块 `target/failsafe-reports/` 的 StarterLoggingIT 报告确认 3 项全部通过。测试直接调用处理器和回调，不涉及真实 HTTP、broker、审计、跨窗口计数或生产日志采集链路。
