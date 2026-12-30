package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.starter.audit.AuditAutoConfiguration;
import com.cloud.framework.starter.audit.invocation.AuditInterceptor;
import com.cloud.framework.starter.audit.resolver.AuditActionResolver;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import static com.cloud.framework.starter.audit.definition.AuditExpressions.ExpressionSource.METHOD_ARGUMENTS;
import static com.cloud.framework.starter.audit.definition.AuditExpressions.ExpressionSource.RETURN_VALUE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.core.response.PageResult;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.FrameworkException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Method;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
    void shouldBlockInterceptedCallWithUnknownPolicy() {
        try (AnnotationConfigApplicationContext context = start(PageApi.class)) {
            Runnable target = () -> {
                throw new AssertionError("Unclassified call must not run");
            };
            ProxyFactory proxy = new ProxyFactory(target);
            proxy.addAdvice(context.getBean(AuditInterceptor.class));
            Runnable operation = (Runnable) proxy.getProxy();
            FrameworkException failure = assertThrows(FrameworkException.class, operation::run);
            assertEquals("100540", failure.getErrorCode());
        }
    }

    @Test
    void shouldKeepOriginalProfileOrderWhenCallerChangesList() throws NoSuchMethodException {
        List<AuditReturnFailureProfile> profiles = new ArrayList<>();
        profiles.add(new ResultAuditReturnFailureProfile());
        AuditDefinitionFactory factory = new AuditDefinitionFactory(null, profiles);
        profiles.add(0, method -> true);
        Method page = PageApi.class.getMethod("page");
        AuditDefinition definition = factory.create(PageApi.class, page, page.getAnnotation(Audit.class));
        assertEquals("!success", definition.returnFailureWhen().getExpressionString());
        assertEquals(List.of("errorCode", "errorMessage"), List.copyOf(definition.onReturnFailure().keySet()));
    }

    @Test
    void shouldResolveInterfaceMethodsOnProxiesAndCachePerTargetType() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("one", new ProxyFactory(new Service()).getProxy());
            context.getBeanFactory().registerSingleton("two", new Service());
            context.registerBean(AuditActionResolver.class, () -> (method, target, arguments) -> target.getSimpleName());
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
        AuditExpressions expressions = new AuditExpressions("@Audit " + AuditDefinition.formatMethodSignature(method),
                method, new DefaultParameterNameDiscoverer() {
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
        AuditExpressions expressions = new AuditExpressions("@Audit " + AuditDefinition.formatMethodSignature(method),
                method, new DefaultParameterNameDiscoverer());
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
    void shouldApplyBaseResultDefaultsToPageResult() throws Exception {
        try (AnnotationConfigApplicationContext context = start(PageApi.class)) {
            AuditDefinition definition = context.getBean(AuditDefinitionRegistry.class)
                    .get(PageApi.class.getMethod("page"), PageApi.class);
            assertNotNull(definition);
            SimpleEvaluationContext inputs = SimpleEvaluationContext.forReadOnlyDataBinding().build();
            assertEquals(false, definition.returnFailureWhen().getValue(inputs, PageResult.success(List.of("a"), 1L)));
            PageResult<String> failure = PageResult.failure("123456", "rejected");
            assertEquals(true, definition.returnFailureWhen().getValue(inputs, failure));
            assertEquals(List.of("errorCode", "errorMessage"), List.copyOf(definition.onReturnFailure().keySet()));
            assertEquals("123456", definition.onReturnFailure().get("errorCode").getValue(inputs, failure));
            assertEquals("rejected", definition.onReturnFailure().get("errorMessage").getValue(inputs, failure));
        }
    }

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
            context.registerBean(AuditActionResolver.class, () -> (method, target, arguments) -> "#{literal}");
            context.registerBean(AuditReturnFailureProfile.class, CustomProfileReturn::new);
            enable(context, Api.class);
            AuditDefinition definition = context.getBean(AuditDefinitionRegistry.class)
                    .get(Api.class.getMethod("publish", Command.class), Api.class);
            assertEquals("#{literal}", definition.action().getValue());
            assertEquals("false", definition.returnFailureWhen().getExpressionString());
        }
    }

    @Test
    void shouldTryEvenTheLowestPriorityProfileBeforeFallback() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(AuditReturnFailureProfile.class, () -> new AuditReturnFailureProfile() {
                @Override
                public int getOrder() {
                    return LOWEST_PRECEDENCE;
                }

                @Override
                public boolean supports(Method method) {
                    return true;
                }

                @Override
                public String returnFailureWhen() {
                    return "false";
                }
            });
            context.register(LazyService.class);
            enable(context, PageApi.class);
            AuditDefinitionRegistry registry = context.getBean(AuditDefinitionRegistry.class);
            assertEquals("!success", registry.get(PageApi.class.getMethod("page"), PageApi.class)
                    .returnFailureWhen().getExpressionString());
            assertEquals("false", registry.get(LazyService.class.getMethod("run"), LazyService.class)
                    .returnFailureWhen().getExpressionString());
        }
    }

    @Test
    void shouldSkipScanByDefault() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(AuditAutoConfiguration.class, MissingAction.class)) {
            assertTrue(context.getBeansOfType(AuditDefinitionRegistry.class).isEmpty());
        }
    }

    @Test
    void shouldFailDuringRefreshForMissingAction() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            BeanInitializationException failure = assertThrows(BeanInitializationException.class,
                    () -> enable(context, MissingAction.class));
            assertTrue(failure.getCause() instanceof FrameworkException);
            assertTrue(failure.getMessage().contains("MissingAction#run("));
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
        assertEquals("100004", failure.getErrorCode());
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
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.registerBean(Clock.class, Clock::systemUTC);
        context.register(type, AuditAutoConfiguration.class, NoopRecorder.class);
        context.registerBean(AuditPrincipalResolver.class, () -> (method, target, arguments) -> "test");
        context.refresh();
    }

    static class PageApi {
        @Audit(resourceType = "config", action = "page")
        public PageResult<String> page() {
            throw new AssertionError();
        }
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

    static class CustomProfileReturn implements AuditReturnFailureProfile {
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

    static final class NoopRecorder implements AuditRecorder<AuditRecord> {
        @Override
        public void record(AuditRecord record) {
        }
    }
}
