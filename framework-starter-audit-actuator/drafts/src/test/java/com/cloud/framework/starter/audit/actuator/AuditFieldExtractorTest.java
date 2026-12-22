package com.cloud.framework.starter.audit.actuator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.ParseException;

class AuditFieldExtractorTest {
    @Test
    void shouldReadNamedArgumentsRecordPropertiesAndMapKeys() {
        List<FieldPlan> plan = AuditFieldExtractor.compile(fields("requestFields"));
        Map<String, Object> arguments = Map.of("command", new Publication(13),
                "headers", Map.of("x-request-id", "op-1"), "revision", "rev-42");

        Map<String, Object> result = AuditFieldExtractor.extractArguments(arguments, plan);

        assertEquals(Map.of("version", 13, "requestId", "op-1", "revision", "rev-42"), result);
        assertEquals(List.of("version", "requestId", "revision"), List.copyOf(result.keySet()));
        assertThrows(UnsupportedOperationException.class, result::clear);
    }

    @Test
    void shouldReadOutputPropertiesFromObjectsAndMaps() {
        List<FieldPlan> plan = AuditFieldExtractor.compile(fields("rootProperty"));

        assertEquals(Map.of("snapshotVersion", 13), AuditFieldExtractor.extract(new Publication(13), plan));
        assertEquals(Map.of("snapshotVersion", 14), AuditFieldExtractor.extract(Map.of("snapshotVersion", 14), plan));
        assertEquals(Map.of(), AuditFieldExtractor.extract(null, plan));
    }

    @Test
    void shouldSelectWholeRootByExplicitName() {
        List<FieldPlan> plan = AuditFieldExtractor.compile(fields("wholeRoot"));
        Publication source = new Publication(13);

        assertSame(source, AuditFieldExtractor.extract(source, plan).get("publication"));
    }

    @Test
    void shouldOmitNullValuesUsingSafeNavigation() {
        List<FieldPlan> plan = AuditFieldExtractor.compile(fields("requestFields"));
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("command", null);
        arguments.put("headers", Map.of());
        arguments.put("revision", null);

        assertEquals(Map.of(), AuditFieldExtractor.extractArguments(arguments, plan));
    }

    @Test
    void shouldReadFrameworkErrorProperties() {
        List<FieldPlan> plan = AuditFieldExtractor.compile(declaration("defaultError").output().onError());
        FrameworkError error = FrameworkError.ILLEGAL_STATE;

        assertEquals(Map.of("errorCode", error.getErrorCode(), "errorMessage", error.getErrorMessage()),
                AuditFieldExtractor.extract(error, plan));
    }

    @Test
    void shouldRejectInvalidSyntaxDuringCompilation() {
        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> AuditFieldExtractor.compile(fields("invalidSyntax")));

        assertEquals(FrameworkError.ILLEGAL_ARGUMENT.getErrorCode(), failure.getErrorCode());
        assertInstanceOf(ParseException.class, failure.getCause());
    }

    @Test
    void shouldRejectDuplicateInferredAndExplicitNamesDuringCompilation() {
        for (String declaration : List.of("inferredDuplicates", "explicitDuplicates", "mixedDuplicates")) {
            FrameworkException failure = assertThrows(FrameworkException.class,
                    () -> AuditFieldExtractor.compile(fields(declaration)));

            assertEquals(FrameworkError.ILLEGAL_ARGUMENT.getErrorCode(), failure.getErrorCode());
            assertTrue(failure.getMessage().contains("Specify distinct names"));
        }
    }

    @Test
    void shouldRequireAnExplicitNameForWholeRootAndIndexedValues() {
        for (String declaration : List.of("unnamedRoot", "unnamedIndex")) {
            FrameworkException failure = assertThrows(FrameworkException.class,
                    () -> AuditFieldExtractor.compile(fields(declaration)));

            assertTrue(failure.getMessage().contains("requires an explicit name"));
        }
    }

    @Test
    void shouldReuseACompiledPlanWithIndependentArgumentValues() {
        Audit.Field[] declarations = fields("scalar");
        List<FieldPlan> plan = AuditFieldExtractor.compile(declarations);
        declarations[0] = fields("invalidSyntax")[0];

        assertThrows(UnsupportedOperationException.class, plan::clear);
        assertEquals(Map.of("value", "first"), AuditFieldExtractor.extractArguments(Map.of("value", "first"), plan));
        assertEquals(Map.of("value", "second"), AuditFieldExtractor.extractArguments(Map.of("value", "second"), plan));
    }

    @Test
    void shouldKeepTheCauseOfAnUnreadablePropertyWithoutPuttingValuesInTheMessage() {
        List<FieldPlan> plan = AuditFieldExtractor.compile(fields("failingGetter"));
        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> AuditFieldExtractor.extract(new BrokenPublication(), plan));

        assertEquals("Cannot evaluate audit field expression 'snapshotVersion'", failure.getMessage());
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        assertEquals("private diagnostic", cause.getMessage());
    }

    @Test
    void shouldRejectEvaluationOfFunctionsKeptInVariables() {
        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> AuditFieldExtractor.compile("#callback()", "value"));

        assertEquals("Audit field expressions do not support functions", failure.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"#metadata['revision'] = 'changed'", "#metadata['revision']++",
            "#metadata.clear()", "#metadata.class", "T(java.lang.String)", "new java.lang.String()", "@someBean"})
    void shouldRejectWritesAndPrivilegedFeaturesInTheReadOnlyContext(String expression) {
        Map<String, String> metadata = new LinkedHashMap<>(Map.of("revision", "1"));
        List<FieldPlan> plan = List.of(AuditFieldExtractor.compile(expression, "value"));

        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> AuditFieldExtractor.extractArguments(Map.of("metadata", metadata), plan));

        assertInstanceOf(EvaluationException.class, failure.getCause());
        assertEquals(Map.of("revision", "1"), metadata);
    }

    private static Audit.Field[] fields(String method) {
        return declaration(method).input();
    }

    private static Audit declaration(String method) {
        try {
            return AuditFieldExtractorTest.class.getDeclaredMethod(method).getAnnotation(Audit.class);
        } catch (NoSuchMethodException failure) {
            throw new AssertionError(failure);
        }
    }

    record Publication(int snapshotVersion) { }

    static final class BrokenPublication {
        public int getSnapshotVersion() {
            throw new IllegalStateException("private diagnostic");
        }
    }

    @Audit(resourceType = "DRAFT", input = {
            @Audit.Field(value = "#command?.snapshotVersion", name = "version"),
            @Audit.Field(value = "#headers['x-request-id']", name = "requestId"),
            @Audit.Field("#revision")
    })
    void requestFields() { }

    @Audit(resourceType = "DRAFT", input = @Audit.Field("snapshotVersion"))
    void rootProperty() { }

    @Audit(resourceType = "DRAFT", input = @Audit.Field(value = "#root", name = "publication"))
    void wholeRoot() { }

    @Audit(resourceType = "DRAFT")
    void defaultError() { }

    @Audit(resourceType = "DRAFT", input = @Audit.Field("#request..id"))
    void invalidSyntax() { }

    @Audit(resourceType = "DRAFT", input = {@Audit.Field("#order.id"), @Audit.Field("#request.id")})
    void inferredDuplicates() { }

    @Audit(resourceType = "DRAFT", input = {
            @Audit.Field(value = "#first", name = "value"), @Audit.Field(value = "#second", name = "value")
    })
    void explicitDuplicates() { }

    @Audit(resourceType = "DRAFT", input = {@Audit.Field("#order.id"), @Audit.Field(value = "#request.revision", name = "id")})
    void mixedDuplicates() { }

    @Audit(resourceType = "DRAFT", input = @Audit.Field("#root"))
    void unnamedRoot() { }

    @Audit(resourceType = "DRAFT", input = @Audit.Field("#headers['x-request-id']"))
    void unnamedIndex() { }

    @Audit(resourceType = "DRAFT", input = @Audit.Field("#value"))
    void scalar() { }

    @Audit(resourceType = "DRAFT", input = @Audit.Field("snapshotVersion"))
    void failingGetter() { }
}
