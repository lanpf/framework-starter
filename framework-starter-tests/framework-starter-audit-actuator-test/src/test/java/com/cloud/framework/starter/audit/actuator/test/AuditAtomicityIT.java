package com.cloud.framework.starter.audit.actuator.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.audit.AuditAutoConfiguration;
import com.cloud.framework.starter.audit.failure.AuditError;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

/** 应用示例以同一 JDBC 连接控制提交边界。框架只负责拦截和传播失败。 */
class AuditAtomicityIT {

    @Test
    void shouldCommitBusinessChangeAndAuditTogether() throws SQLException {
        exercise("publish", 1, 1);
    }

    @Test
    void shouldBlockBeforeMutationOnMissingPrincipal() throws SQLException {
        exercise("missingActor", 0, 0);
    }

    @Test
    void shouldRollBackBusinessChangeWhenAuditConstraintFails() throws SQLException {
        exercise("rejectWrite", 1, 0);
    }

    @Test
    void shouldRollBackBothOnBusinessFailure() throws SQLException {
        exercise("failBusiness", 1, 0);
    }

    @Test
    void shouldRollBackWhenBusinessAndRequiredWriteBothFail() throws SQLException {
        exercise("doubleFailure", 1, 0);
    }

    @Test
    void shouldRollBackEvenWhenBusinessDisablesSuppression() throws SQLException {
        exercise("noSuppression", 1, 0);
    }

    @Test
    void shouldPreventCommitAfterCatchingRequiredFailure() throws SQLException {
        exercise("caught", 1, 0);
    }

    @Test
    void shouldCommitBusinessWhenIsolatedBestEffortWriteFails() throws SQLException {
        exercise("optional", 1, 1);
    }

    @Test
    void shouldCommitFailureResultWithItsHistory() throws SQLException {
        exercise("decline", 1, 1);
    }

    @Test
    void shouldRejectRequiredDeclarationWhenDisabled() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(AuditAutoConfiguration.class);
            context.registerBean(Operation.class, () -> new Operation(new Application(null)));
            BeanInitializationException failure = assertThrows(BeanInitializationException.class, context::refresh);
            assertTrue(failure.getMessage().contains("Required audit is disabled"));
        }
    }

    private void exercise(String action, int calls, int committed) throws SQLException {
        String url = "jdbc:h2:mem:" + UUID.randomUUID();
        try (Connection connection = DriverManager.getConnection(url);
             AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("create table changes(id int primary key)");
                statement.execute("create table history(action varchar check(action in ('publish','failBusiness','decline')), outcome varchar)");
            }
            Application app = new Application(connection);
            context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
            context.registerBean(Application.class, () -> app);
            context.registerBean(Clock.class, Clock::systemUTC);
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(AuditPrincipalResolver.class,
                    () -> (method, target, args) -> action.equals("missingActor") ? "" : "alice");
            context.register(AuditAutoConfiguration.class, Operation.class);
            context.refresh();
            Operation proxy = context.getBean(Operation.class);
            switch (action) {
                case "publish", "optional", "decline" -> app.execute(proxy, action);
                case "caught" -> {
                    app.execute(proxy, action);
                    assertTrue(app.rollbackOnly);
                }
                case "doubleFailure", "noSuppression" -> {
                    RuntimeException original = action.equals("noSuppression")
                            ? new WithoutSuppression() : new IllegalStateException("business failure");
                    app.original = original;
                    assertSame(original, assertThrows(RuntimeException.class, () -> app.execute(proxy, action)));
                    assertEquals(1, app.rejections);
                    if (action.equals("noSuppression")) {
                        assertEquals(0, original.getSuppressed().length);
                    } else {
                        assertEquals(1, original.getSuppressed().length);
                        FrameworkException attached = (FrameworkException) original.getSuppressed()[0];
                        assertEquals("100540", attached.getErrorCode());
                        assertTrue(attached.getCause().getCause() instanceof SQLException);
                    }
                }
                case "failBusiness" -> {
                    IllegalStateException failure = assertThrows(IllegalStateException.class, () -> app.execute(proxy, action));
                    assertEquals("business failure", failure.getMessage());
                    assertEquals(AuditRecord.Outcome.FAILURE, app.written);
                }
                default -> {
                    FrameworkException failure = assertThrows(FrameworkException.class, () -> app.execute(proxy, action));
                    assertEquals(AuditError.REQUIRED_AUDIT_FAILED.errorCode(), failure.getErrorCode());
                    if (action.equals("rejectWrite")) {
                        assertTrue(failure.getCause().getCause() instanceof SQLException);
                    }
                }
            }
            assertEquals(calls, app.calls);
            try (Connection observer = DriverManager.getConnection(url)) {
                assertEquals(committed, count(observer, "select count(*) from changes"));
                int history = action.equals("optional") ? 0 : committed;
                assertEquals(history, count(observer, "select count(*) from history"));
                assertEquals(action.equals("publish") ? 1 : 0, count(observer,
                        "select count(*) from history where action='publish' and outcome='SUCCESS'"));
                assertEquals(action.equals("decline") ? 1 : 0, count(observer,
                        "select count(*) from history where action='decline' and outcome='FAILURE'"));
                if (action.equals("optional")) {
                    assertEquals(1, app.rejections);
                    assertEquals(AuditPolicy.BEST_EFFORT, app.policy);
                } else if (calls > 0) {
                    assertEquals(AuditPolicy.REQUIRED, app.policy);
                }
            }
        }
    }

    private static int count(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    static class WithoutSuppression extends RuntimeException {
        WithoutSuppression() {
            super("business failure", null, false, true);
        }
    }

    static class Application implements AuditRecorder<AuditRecord> {
        private final Connection connection;
        private int calls;
        private int rejections;
        private boolean rollbackOnly;
        private RuntimeException original;
        private AuditPolicy policy;
        private AuditRecord.Outcome written;

        Application(Connection connection) {
            this.connection = connection;
        }

        void execute(Operation proxy, String action) throws SQLException {
            connection.setAutoCommit(false);
            try {
                try {
                    switch (action) {
                        case "optional" -> proxy.optional();
                        case "decline" -> assertTrue(!proxy.decline().isSuccess());
                        default -> proxy.update(action);
                    }
                } catch (FrameworkException failure) {
                    if (!action.equals("caught")
                            || !AuditError.REQUIRED_AUDIT_FAILED.errorCode().equals(failure.getErrorCode())) {
                        throw failure;
                    }
                    rollbackOnly = true;
                }
                if (rollbackOnly) {
                    connection.rollback();
                } else {
                    connection.commit();
                }
            } catch (SQLException | RuntimeException | Error failure) {
                connection.rollback();
                throw failure;
            }
        }

        @Override
        public void record(AuditRecord record) {
            policy = record.policy();
            try {
                if (policy == AuditPolicy.BEST_EFFORT) {
                    try (Connection isolated = DriverManager.getConnection(connection.getMetaData().getURL())) {
                        insert(isolated, record);
                    }
                } else {
                    insert(connection, record);
                }
            } catch (SQLException failure) {
                rejections++;
                throw new IllegalStateException("History insert failed", failure);
            }
        }

        private void insert(Connection target, AuditRecord record) throws SQLException {
            try (PreparedStatement insert = target.prepareStatement("insert into history values (?, ?)")) {
                insert.setString(1, record.action());
                insert.setString(2, record.outcome().name());
                insert.executeUpdate();
                written = record.outcome();
            }
        }
    }

    public static class Operation {
        private final Application app;

        Operation(Application app) {
            this.app = app;
        }

        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "config", action = "#{#action}")
        public void update(String action) throws SQLException {
            change();
            if (app.original != null) {
                throw app.original;
            }
            if (action.equals("failBusiness")) {
                throw new IllegalStateException("business failure");
            }
        }

        @Audit(resourceType = "config", action = "optional")
        public void optional() throws SQLException {
            change();
        }

        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "config", action = "decline")
        public Result<Void> decline() throws SQLException {
            change();
            return Result.failure("42", "declined");
        }

        private void change() throws SQLException {
            app.calls++;
            try (Statement statement = app.connection.createStatement()) {
                statement.executeUpdate("insert into changes values (1)");
            }
        }
    }
}
