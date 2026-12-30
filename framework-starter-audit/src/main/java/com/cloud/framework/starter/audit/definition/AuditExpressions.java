package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.ParseException;
import org.springframework.expression.ParserContext;
import org.springframework.expression.common.CompositeStringExpression;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.Assign;
import org.springframework.expression.spel.ast.BeanReference;
import org.springframework.expression.spel.ast.CompoundExpression;
import org.springframework.expression.spel.ast.ConstructorReference;
import org.springframework.expression.spel.ast.FunctionReference;
import org.springframework.expression.spel.ast.MethodReference;
import org.springframework.expression.spel.ast.OpDec;
import org.springframework.expression.spel.ast.OpInc;
import org.springframework.expression.spel.ast.PropertyOrFieldReference;
import org.springframework.expression.spel.ast.TypeReference;
import org.springframework.expression.spel.ast.VariableReference;
import org.springframework.expression.spel.standard.SpelExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.util.StringUtils;

/** 按方法校验只读表达式。遍历 Spring 语法树，避免把字符串常量中的 # 识别为变量。 */
@RequiredArgsConstructor
final class AuditExpressions {

    /** 表达式可以访问的数据来源，与审计载荷的字段名无关。 */
    enum ExpressionSource {
        /** 通过具名方法参数取值，例如 {@code #cmd.version}。 */
        METHOD_ARGUMENTS,
        /** 以方法返回值为根对象取值，例如 {@code data.version}。 */
        RETURN_VALUE
    }

    private final String methodLocation;
    private final Method method;
    private final ParameterNameDiscoverer discoverer;
    private final SpelExpressionParser parser = new SpelExpressionParser();
    private String[] parameters;

    Expression template(String text, String attribute) {
        return parse(text, attribute, ExpressionSource.METHOD_ARGUMENTS, ParserContext.TEMPLATE_EXPRESSION);
    }

    Expression optional(String text, String attribute, ExpressionSource source) {
        return StringUtils.hasText(text) ? parse(text, attribute, source, null) : null;
    }

    Map<String, Expression> fields(List<AuditReturnFailureProfile.Field> fields, String attribute,
                                   ExpressionSource source) {
        Map<String, Expression> result = new LinkedHashMap<>();
        for (AuditReturnFailureProfile.Field field : fields) {
            String location = location(attribute);
            String message = location + " requires nonblank field name and value";
            Require.notBlank(field.name(), () -> FrameworkException.configurationInvalid(message));
            Require.notBlank(field.value(), () -> FrameworkException.configurationInvalid(message));
            Require.state(!result.containsKey(field.name()),
                    () -> FrameworkException.configurationInvalid(location + " duplicate field " + field.name()));
            result.put(field.name(), parse(field.value(), attribute + "." + field.name(), source, null));
        }
        return result;
    }

    private Expression parse(String text, String attribute, ExpressionSource source, ParserContext context) {
        String location = location(attribute);
        try {
            Expression expression = parser.parseExpression(text, context);
            validate(expression, source, location);
            return expression;
        } catch (ParseException | IllegalArgumentException failure) {
            throw FrameworkException.configurationInvalid(location + " invalid SpEL", failure);
        }
    }

    private void validate(Expression expression, ExpressionSource source, String location) {
        if (expression instanceof CompositeStringExpression composite) {
            for (Expression part : composite.getExpressions()) {
                validate(part, source, location);
            }
        } else if (expression instanceof SpelExpression spel) {
            checkNode(spel.getAST(), source, false, location);
        }
    }

    private void checkNode(SpelNode node, ExpressionSource source, boolean nestedProperty, String location) {
        Require.state(source == ExpressionSource.RETURN_VALUE || nestedProperty || !(node instanceof PropertyOrFieldReference),
                () -> FrameworkException.configurationInvalid(location + " use #parameterName to reference a method argument"));
        Require.state(!(node instanceof Assign || node instanceof OpInc || node instanceof OpDec
                || node instanceof BeanReference || node instanceof TypeReference || node instanceof ConstructorReference
                || node instanceof FunctionReference || node instanceof MethodReference),
                () -> FrameworkException.configurationInvalid(location + " requires read-only SpEL"));
        if (node instanceof VariableReference variable) {
            String name = variable.toStringAST().substring(1);
            if ("root".equals(name) || "this".equals(name)) {
                Require.state(source == ExpressionSource.RETURN_VALUE,
                        () -> FrameworkException.configurationInvalid(location + " requires a named parameter"));
            } else {
                Require.state(source == ExpressionSource.METHOD_ARGUMENTS,
                        () -> FrameworkException.configurationInvalid(location + " must use the return value as root"));
                if (parameters == null) {
                    parameters = discoverer.getParameterNames(method);
                }
                Require.state(parameters != null,
                        () -> FrameworkException.configurationInvalid(location + " missing parameter names, compile with -parameters"));
                Require.state(Arrays.asList(parameters).contains(name),
                        () -> FrameworkException.configurationInvalid(location + " unknown parameter #" + name));
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            checkNode(node.getChild(i), source, node instanceof CompoundExpression && i > 0, location);
        }
    }

    private String location(String attribute) {
        return methodLocation + " " + attribute;
    }
}
