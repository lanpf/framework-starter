package com.cloud.framework.starter.audit.actuator;

import static com.cloud.framework.starter.audit.actuator.AuditExpressions.ExpressionSource.METHOD_ARGUMENTS;
import static com.cloud.framework.starter.audit.actuator.AuditExpressions.ExpressionSource.RETURN_VALUE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.FrameworkException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.aop.Advisor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.MapPropertySource;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

class AuditDefinitionTest {

    @Test
    void shouldResolveInterfaceMethodsOnProxiesAndCachePerTargetType() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("one", new ProxyFactory(new Service()).getProxy());
            context.getBeanFactory().registerSingleton("two", new Service());
            context.registerBean(AuditActionResolver.class, () -> (method, target) -> Optional.of(target.getSimpleName()));
            enable(context, OtherService.class);
            AuditDefinitionRegistry registry = context.getBean(AuditDefinitionRegistry.class);
            Method method = Contract.class.getMethod("execute");
            AuditDefinition definition = registry.get(method, Service.class);
            assertNotNull(definition);
            assertSame(definition, registry.get(Service.class.getMethod("execute"), Service.class));
            assertEquals("Service", definition.action().getValue());
            assertEquals("OtherService", registry.get(method, OtherService.class).action().getValue());
        }
    }

    @Test
    void shouldRequireParameterMetadataOnlyForActualReferences() throws Exception {
        Method method = Api.class.getMethod("publish", Command.class);
        AuditExpressions expressions = new AuditExpressions(method, new DefaultParameterNameDiscoverer() {
            @Override
            public String[] getParameterNames(Method target) {
                return null;
            }
        });
        assertEquals("fixed", expressions.template("fixed", "action").getValue());
        assertEquals("#cmd", expressions.optional("'#cmd'", "correlationId", METHOD_ARGUMENTS).getValue());
        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> expressions.template("config-#{#cmd.type}", "resourceType"));
        assertTrue(failure.getMessage().contains("-parameters"));
    }

    @Test
    void shouldDistinguishNamedArgumentsFromReturnRoot() throws Exception {
        Method method = Api.class.getMethod("publish", Command.class);
        AuditExpressions expressions = new AuditExpressions(method, new DefaultParameterNameDiscoverer());
        SimpleEvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding().build();
        context.setVariable("cmd", new Command("config", 12, "op-123"));

        assertEquals(12, expressions.optional("#cmd.version", "correlationId", METHOD_ARGUMENTS).getValue(context));
        assertEquals(true, expressions.optional("#root.success", "returnFailureWhen", RETURN_VALUE)
                .getValue(context, Result.success()));
        assertThrows(FrameworkException.class,
                () -> expressions.optional("#root.version", "correlationId", METHOD_ARGUMENTS));
        assertThrows(FrameworkException.class,
                () -> expressions.optional("#cmd.version", "returnFailureWhen", RETURN_VALUE));
    }

    interface Contract {
        @Audit(resourceType = "r")
        void execute();
    }

    static class Service implements Contract {
        @Override
        public void execute() {}
    }

    static class OtherService extends Service {}

    @Test
    void shouldCompileOnceAndUseResultDefaults() throws Exception {
        try (AnnotationConfigApplicationContext context = start(Api.class)) {
            AuditDefinitionRegistry registry = context.getBean(AuditDefinitionRegistry.class);
            Method method = Api.class.getMethod("publish", Command.class);
            AuditDefinition definition = registry.get(method, Api.class);
            assertNotNull(definition);
            assertSame(definition, registry.get(method, Api.class));
            assertEquals(1, context.getBeansOfType(Advisor.class).size());
            SimpleEvaluationContext inputs = SimpleEvaluationContext.forReadOnlyDataBinding().build();
            inputs.setVariable("cmd", new Command("config", 12, "op-123"));
            assertEquals("gateway-config", definition.resourceType().getValue(inputs));
            assertEquals("gateway.draft.publish", definition.action().getValue(inputs));
            assertEquals("op-123", definition.correlationId().getValue(inputs));
            assertEquals(12, definition.input().get("version").getValue(inputs));
            Result<Integer> success = Result.success(13);
            assertEquals(false, definition.returnFailureWhen().getValue(inputs, success));
            assertEquals(13, definition.onReturnSuccess().get("version").getValue(inputs, success));
            Result<Void> failure = Result.failure("123456", "rejected");
            assertEquals(true, definition.returnFailureWhen().getValue(inputs, failure));
            assertEquals(List.of("errorCode", "errorMessage"), List.copyOf(definition.onReturnFailure().keySet()));
            assertEquals("123456", definition.onReturnFailure().get("errorCode").getValue(inputs, failure));
            assertEquals("rejected", definition.onReturnFailure().get("errorMessage").getValue(inputs, failure));
            assertThrows(UnsupportedOperationException.class, definition.input()::clear);
            assertThrows(UnsupportedOperationException.class, definition.onReturnFailure()::clear);
            assertThrows(UnsupportedOperationException.class, definition.onReturnSuccess()::clear);
        }
    }

    @Test
    void shouldApplyOverridesIndependently() throws Exception {
        try (AnnotationConfigApplicationContext context = start(Api.class)) {
            AuditDefinitionRegistry registry = context.getBean(AuditDefinitionRegistry.class);
            AuditDefinition first = registry.get(Api.class.getMethod("first"), Api.class);
            assertEquals("explicit", first.action().getValue());
            assertEquals("false", first.returnFailureWhen().getExpressionString());
            assertEquals(2, first.onReturnFailure().size());
            AuditDefinition second = registry.get(Api.class.getMethod("second"), Api.class);
            assertEquals("!success", second.returnFailureWhen().getExpressionString());
            assertEquals(List.of("reason"), List.copyOf(second.onReturnFailure().keySet()));
        }
    }

    @Test
    void shouldDiscoverComposedAnnotationOnLazyBeanWithoutCreatingIt() throws Exception {
        try (AnnotationConfigApplicationContext context = start(LazyService.class)) {
            AuditDefinitionRegistry registry = context.getBean(AuditDefinitionRegistry.class);
            AuditDefinition definition = registry.get(LazyService.class.getMethod("run"), LazyService.class);
            assertEquals("plain", definition.resourceType().getValue());
            assertNull(definition.correlationId());
            assertNull(definition.returnFailureWhen());
            assertTrue(definition.onReturnFailure().isEmpty());
            assertNull(registry.get(Object.class.getMethod("toString"), LazyService.class));
        }
    }

    @Test
    void shouldUseCustomResolverAndProfile() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(AuditActionResolver.class, () -> (method, target) -> Optional.of("#{literal}"));
            context.registerBean(AuditFailureProfile.class, CustomProfile::new);
            enable(context, Api.class);
            AuditDefinition definition = context.getBean(AuditDefinitionRegistry.class)
                    .get(Api.class.getMethod("publish", Command.class), Api.class);
            assertEquals("#{literal}", definition.action().getValue());
            assertEquals("false", definition.returnFailureWhen().getExpressionString());
        }
    }

    @Test
    void shouldSkipScanByDefault() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(AuditActuatorAutoConfiguration.class, MissingAction.class)) {
            assertTrue(context.getBeansOfType(AuditDefinitionRegistry.class).isEmpty());
        }
    }

    @Test
    void shouldFailDuringRefreshForMissingAction() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            BeanInitializationException failure = assertThrows(BeanInitializationException.class,
                    () -> enable(context, MissingAction.class));
            assertTrue(failure.getCause() instanceof FrameworkException);
            assertTrue(failure.getMessage().contains("MissingAction.run"));
            assertTrue(failure.getMessage().contains("action"));
        }
    }

    @ParameterizedTest
    @CsvSource({"blank,resourceType", "badTemplate,resourceType", "unknown,correlationId",
            "bare,input", "badName,resourceType", "duplicate,input", "blankKey,input", "badCondition,returnFailureWhen", "write,input",
            "wrongRoot,onReturnSuccess", "async,synchronous", "asyncVoid,synchronous", "hidden,proxyable", "malformed,onReturnFailure"})
    void shouldRejectInvalidDeclarationsWithMethodAndAttribute(String methodName, String expected) throws Exception {
        Method method = Invalid.class.getDeclaredMethod(methodName);
        AuditDefinitionFactory factory = new AuditDefinitionFactory(null, List.of(methodType -> true));
        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> factory.create(Invalid.class, method, method.getAnnotation(Audit.class)));
        assertTrue(failure.getMessage().contains(methodName), failure::getMessage);
        assertTrue(failure.getMessage().contains(expected), failure::getMessage);
    }

    private static AnnotationConfigApplicationContext start(Class<?> type) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        enable(context, type);
        return context;
    }

    private static void enable(AnnotationConfigApplicationContext context, Class<?> type) {
        context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("test", Map.of("framework.audit.enabled", "true")));
        context.register(type, AuditActuatorAutoConfiguration.class);
        context.registerBean(AuditPrincipalResolver.class, () -> () -> "test");
        context.registerBean(org.springframework.boot.actuate.audit.InMemoryAuditEventRepository.class);
        context.refresh();
    }

    record Command(String type, int version, String id) {}

    @RestController
    static class Api {
        @PostMapping(name = "gateway.draft.publish")
        @Audit(resourceType = "gateway-#{#cmd.type}", correlationId = "#cmd.id",
                input = @Audit.Field(name = "version", value = "#cmd.version"),
                onReturnSuccess = @Audit.Field(name = "version", value = "data"))
        public Result<Integer> publish(Command cmd) { throw new AssertionError(); }

        @PostMapping(name = "fallback")
        @Audit(resourceType = "config", action = "explicit", returnFailureWhen = "false")
        public Result<Void> first() { throw new AssertionError(); }

        @Audit(resourceType = "config", action = "replace",
                onReturnFailure = @Audit.Field(name = "reason", value = "message"))
        public Result<Void> second() { throw new AssertionError(); }
    }

    @Audit(resourceType = "plain", action = "run")
    @Retention(RetentionPolicy.RUNTIME)
    @interface Run {}

    @Lazy
    static class LazyService {
        LazyService() { throw new AssertionError(); }

        @Run
        public void run() {}
    }

    static class MissingAction {
        @Audit(resourceType = "config")
        public void run() {}
    }

    static class CustomProfile implements AuditFailureProfile {
        public boolean supports(Method method) { return method.getReturnType() == Result.class; }
        public String returnFailureWhen() { return "false"; }
    }

    static class Invalid {
        @Audit(resourceType = " ", action = "a")
        public void blank() {}

        @Audit(resourceType = "#{", action = "a")
        public void badTemplate() {}

        @Audit(resourceType = "r", action = "a", correlationId = "#missing")
        public void unknown() {}

        @Audit(resourceType = "r", action = "a", input = @Audit.Field(name = "x", value = "cmd.version"))
        public void bare() {}

        @Audit(resourceType = "gateway-#{#missing.type}", action = "a")
        public void badName() {}

        @Audit(resourceType = "r", action = "a", input = {
                @Audit.Field(name = "x", value = "1"), @Audit.Field(name = "x", value = "2")})
        public void duplicate() {}

        @Audit(resourceType = "r", action = "a", input = @Audit.Field(name = " ", value = "1"))
        public void blankKey() {}

        @Audit(resourceType = "r", action = "a", returnFailureWhen = "(")
        public void badCondition() {}

        @Audit(resourceType = "r", action = "a", input = @Audit.Field(name = "x", value = "#x = 1"))
        public void write() {}

        @Audit(resourceType = "r", action = "a", onReturnSuccess = @Audit.Field(name = "x", value = "#cmd.id"))
        public void wrongRoot() {}

        @Audit(resourceType = "r", action = "a")
        public CompletableFuture<Void> async() { throw new AssertionError(); }

        @org.springframework.scheduling.annotation.Async
        @Audit(resourceType = "r", action = "a")
        public void asyncVoid() {}

        @Audit(resourceType = "r", action = "a")
        private void hidden() {}

        @Audit(resourceType = "r", action = "a", onReturnFailure = @Audit.Field(name = "x", value = " "))
        public void malformed() {}
    }
}
