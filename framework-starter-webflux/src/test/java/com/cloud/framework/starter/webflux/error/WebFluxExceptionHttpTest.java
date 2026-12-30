package com.cloud.framework.starter.webflux.error;

import com.cloud.framework.core.request.RequestError;
import com.cloud.framework.kernel.error.BizError;
import com.cloud.framework.kernel.error.BizException;
import com.cloud.framework.kernel.error.ErrorCodeNamespace;
import com.cloud.framework.kernel.error.ErrorCodePrefix;
import com.cloud.framework.kernel.error.Error;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.error.TechException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.reactive.context.AnnotationConfigReactiveWebApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.validation.method.MethodValidationException;
import org.springframework.validation.method.MethodValidationResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.config.EnableWebFlux;
import org.springframework.web.reactive.config.WebFluxConfigurer;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class WebFluxExceptionHttpTest {
    @Test
    void shouldPreserveBusinessErrorsAndReturnServerErrorsForUnexpectedFailures() throws Exception {
        try (AnnotationConfigReactiveWebApplicationContext context = context()) {
            WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
            byte[] business = client.get().uri("/business").exchange().expectStatus().isOk()
                    .expectBody().returnResult().getResponseBody();
            assertFailure(business, "300001", TestBusinessError.REJECTED.errorMessage());
            byte[] framework = client.get().uri("/framework").exchange().expectStatus().is5xxServerError()
                    .expectBody().returnResult().getResponseBody();
            assertFailure(framework, "100020", RequestError.REQUEST_INVALID.errorMessage());
            byte[] technical = client.get().uri("/technical").exchange().expectStatus().isEqualTo(500)
                    .expectBody().returnResult().getResponseBody();
            assertFailure(technical, RequestError.REQUEST_INVALID);
            for (int i = 0; i < 2; i++) {
                byte[] unexpected = client.get().uri("/unexpected").exchange().expectStatus().isEqualTo(500)
                        .expectBody().returnResult().getResponseBody();
                assertFailure(unexpected, FrameworkError.INTERNAL_ERROR);
            }
        }
    }

    @Test
    void shouldTranslateMalformedBodiesAndParameterConversionFailures() throws Exception {
        try (AnnotationConfigReactiveWebApplicationContext context = context()) {
            WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
            byte[] malformed = client.post().uri("/body").contentType(MediaType.APPLICATION_JSON).bodyValue("{")
                    .exchange().expectStatus().isBadRequest().expectBody().returnResult().getResponseBody();
            assertFailure(malformed, RequestError.REQUEST_REJECTED);
            byte[] missing = client.post().uri("/body").contentType(MediaType.APPLICATION_JSON)
                    .exchange().expectStatus().isBadRequest().expectBody().returnResult().getResponseBody();
            assertFailure(missing, RequestError.REQUEST_REJECTED);
            byte[] conversion = client.get().uri("/parameter?count=not-a-number").exchange().expectStatus().isBadRequest()
                    .expectBody().returnResult().getResponseBody();
            assertFailure(conversion, RequestError.REQUEST_REJECTED);
        }
    }

    @Test
    void shouldPreserveProtocolStatusesAndHeaders() throws Exception {
        try (AnnotationConfigReactiveWebApplicationContext context = context()) {
            WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
            byte[] method = client.get().uri("/body").exchange().expectStatus().isEqualTo(405)
                    .expectHeader().valueEquals(HttpHeaders.ALLOW, "POST").expectBody().returnResult().getResponseBody();
            assertFailure(method, RequestError.REQUEST_REJECTED);
            byte[] media = client.post().uri("/body").contentType(MediaType.TEXT_PLAIN).bodyValue("value")
                    .exchange().expectStatus().isEqualTo(415)
                    .expectHeader().valueEquals(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .expectBody().returnResult().getResponseBody();
            assertFailure(media, RequestError.REQUEST_REJECTED);
            byte[] explicit = client.get().uri("/explicit-status").exchange().expectStatus().isEqualTo(429)
                    .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "7").expectBody().returnResult().getResponseBody();
            assertFailure(explicit, RequestError.REQUEST_REJECTED);
            byte[] unavailable = client.get().uri("/unavailable").exchange().expectStatus().isEqualTo(503)
                    .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "2").expectBody().returnResult().getResponseBody();
            assertFailure(unavailable, FrameworkError.INTERNAL_ERROR);
        }
    }

    @Test
    void shouldDistinguishInvalidInputsFromInvalidReturnValues() throws Exception {
        try (AnnotationConfigReactiveWebApplicationContext context = context()) {
            WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
            byte[] body = client.post().uri("/body").contentType(MediaType.APPLICATION_JSON).bodyValue("{\"name\":\"\"}")
                    .exchange().expectStatus().isBadRequest().expectBody().returnResult().getResponseBody();
            assertFailure(body, RequestError.REQUEST_INVALID);
            byte[] parameter = client.get().uri("/parameter?count=0").exchange().expectStatus().isBadRequest()
                    .expectBody().returnResult().getResponseBody();
            assertFailure(parameter, RequestError.REQUEST_INVALID);
            assertThrows(ConstraintViolationException.class,
                    () -> context.getBean(ReturnService.class).value());
            byte[] returned = client.get().uri("/invalid-return").exchange().expectStatus().is5xxServerError()
                    .expectBody().returnResult().getResponseBody();
            assertFailure(returned, FrameworkError.INTERNAL_ERROR);
        }
    }

    @Test
    void shouldTreatInvalidInternalArgumentsAndControllerReturnsAsServerFailures() throws Exception {
        try (var context = context()) {
            WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
            var failure = assertThrows(ConstraintViolationException.class,
                    () -> context.getBean(ReturnService.class).accept(new Payload(" ")));
            assertTrue(failure.getConstraintViolations().stream().anyMatch(violation ->
                    violation.getPropertyPath().toString().endsWith(".name")));
            byte[] invalidInput = client.get().uri("/controller-input?count=0").exchange()
                    .expectStatus().isBadRequest().expectBody().returnResult().getResponseBody();
            assertFailure(invalidInput, RequestError.REQUEST_INVALID);
            for (String path : new String[]{"/internal-input", "/controller-return", "/unattributed", "/empty-result"}) {
                byte[] response = client.get().uri(path).exchange().expectStatus().isEqualTo(500)
                        .expectBody().returnResult().getResponseBody();
                assertFailure(response, FrameworkError.INTERNAL_ERROR);
            }
        }
    }

    @Test
    void shouldDistinguishAdaptedControllerAndServiceViolations() throws Exception {
        try (var context = context(true)) {
            WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
            assertThrows(MethodValidationException.class,
                    () -> context.getBean(ReturnService.class).accept(new Payload(" ")));
            byte[] input = client.get().uri("/controller-input?count=0").exchange()
                    .expectStatus().isBadRequest().expectBody().returnResult().getResponseBody();
            assertFailure(input, RequestError.REQUEST_INVALID);
            for (String path : new String[]{"/internal-input", "/invalid-return", "/controller-return"}) {
                byte[] response = client.get().uri(path).exchange().expectStatus().isEqualTo(500)
                        .expectBody().returnResult().getResponseBody();
                assertFailure(response, FrameworkError.INTERNAL_ERROR);
            }
        }
    }

    private static AnnotationConfigReactiveWebApplicationContext context() {
        return context(false);
    }

    private static AnnotationConfigReactiveWebApplicationContext context(boolean adapt) {
        var context = new AnnotationConfigReactiveWebApplicationContext();
        context.addBeanFactoryPostProcessor(factory -> factory.getBeanDefinition("methodValidationPostProcessor")
                .getPropertyValues().add("adaptConstraintViolations", adapt));
        context.register(HttpConfiguration.class, WebFluxErrorAutoConfiguration.class);
        context.refresh();
        return context;
    }

    private static void assertFailure(byte[] body, Error error) throws Exception {
        assertFailure(body, error.errorCode(), error.errorMessage());
    }

    private static void assertFailure(byte[] body, String code, String message) throws Exception {
        JsonNode json = new ObjectMapper().readTree(body);
        assertEquals(code, json.get("code").asText());
        assertEquals(message, json.get("message").asText());
        assertTrue(json.get("data").isNull());
        assertFalse(new String(body, java.nio.charset.StandardCharsets.UTF_8).contains("internal detail"));
    }

    @Configuration
    @EnableWebFlux
    @Import({Controller.class, ValidatedController.class})
    static class HttpConfiguration implements WebFluxConfigurer {
        @Bean
        LocalValidatorFactoryBean requestValidator() {
            var validator = new LocalValidatorFactoryBean();
            validator.setMessageInterpolator(new ParameterMessageInterpolator());
            return validator;
        }
        @Override
        public org.springframework.validation.Validator getValidator() { return requestValidator(); }

        @Bean
        static org.springframework.validation.beanvalidation.MethodValidationPostProcessor methodValidationPostProcessor(
                @org.springframework.beans.factory.annotation.Qualifier("requestValidator")
                org.springframework.beans.factory.ObjectProvider<jakarta.validation.Validator> validators) {
            var processor = new org.springframework.validation.beanvalidation.MethodValidationPostProcessor();
            processor.setValidatorProvider(validators);
            return processor;
        }

        @Bean
        ReturnService returnService() { return new ReturnService(); }
    }

    public record Payload(@NotBlank String name) { }

    @RestController
    @lombok.RequiredArgsConstructor
    static class Controller {
        private final ReturnService returns;
        @PostMapping(value = "/body", consumes = MediaType.APPLICATION_JSON_VALUE)
        public String body(@Valid @RequestBody Payload payload) { return payload.name(); }
        @GetMapping("/parameter")
        public String parameter(@RequestParam("count") @Min(1) int count) { return String.valueOf(count); }
        @GetMapping("/internal-input")
        public String internalInput() { return returns.accept(new Payload(" ")); }
        @GetMapping("/invalid-return")
        public String invalidReturn() { return returns.value(); }
        @GetMapping("/unattributed")
        public String unattributed() { throw new ConstraintViolationException("internal detail", null); }
        @GetMapping("/empty-result")
        public String emptyResult() { throw new MethodValidationException(MethodValidationResult.emptyResult()); }
        @GetMapping("/business")
        public String business() { throw new TestBusinessException(); }
        @GetMapping("/technical")
        public String technical() {
            throw new TechException(RequestError.REQUEST_INVALID, "internal detail") {};
        }
        @GetMapping("/framework")
        public String framework() { throw new FrameworkException(RequestError.REQUEST_INVALID, "internal detail"); }
        @GetMapping("/unexpected")
        public String unexpected() { throw new IllegalStateException("internal detail"); }
        @GetMapping("/explicit-status")
        public String explicitStatus() {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.RETRY_AFTER, "7");
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "internal detail") {
                @Override
                public HttpHeaders getHeaders() { return headers; }
            };
        }
        @GetMapping("/unavailable")
        public String unavailable() {
            var exception = new org.springframework.web.ErrorResponseException(HttpStatus.SERVICE_UNAVAILABLE);
            exception.getHeaders().set(HttpHeaders.RETRY_AFTER, "2");
            throw exception;
        }
    }

    @RestController
    @org.springframework.validation.annotation.Validated
    static class ValidatedController {
        @GetMapping("/controller-return") @NotNull
        public String controllerReturn() { return null; }

        @GetMapping("/controller-input")
        public String input(@RequestParam("count") @Min(1) int count) {
            throw new AssertionError("Invalid request reached controller");
        }
    }

    @org.springframework.validation.annotation.Validated
    public static class ReturnService {
        public String accept(@Valid Payload payload) {
            throw new AssertionError("Invalid payload reached service");
        }

        @NotNull
        public String value() { return null; }
    }

    enum TestBusinessError implements BizError {
        REJECTED;

        @Override
        public ErrorCodePrefix getPrefix() { return new ErrorCodePrefix(ErrorCodeNamespace.SERVICE, 0); }

        @Override
        public int getLocalCode() { return 1; }

        @Override
        public String getMessage() { return "业务拒绝"; }
    }

    static final class TestBusinessException extends BizException {
        private TestBusinessException() { super(TestBusinessError.REJECTED); }
    }
}
