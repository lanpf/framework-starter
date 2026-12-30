# OutboxLoggingIT

使用 JDK 17 和测试模块的 Logback 配置，无需数据库或 Broker。在工程根目录执行

```bash
mvn -Pintegration-tests -pl :framework-starter-logging-test -am verify -Dit.test=OutboxLoggingIT
```

连续记录 100 组发布结果和扫描。检查 `output.list`，成功发布、信号重试和租约恢复无逐次日志，更新失败和认领丢失各输出一次，级别分别为 ERROR 和 WARN。首次扫描输出一条 INFO，处理 5、发布 3、失败 2、受限 1，结果为 failure。检查本模块 `target/failsafe-reports` 中的报告，预期 1 项通过。
