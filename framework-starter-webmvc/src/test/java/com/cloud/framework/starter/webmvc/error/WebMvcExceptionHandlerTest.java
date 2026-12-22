package com.cloud.framework.starter.webmvc.error;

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
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WebMvcExceptionHandlerTest {
    @Test
    void shouldPreserveBusinessErrorsAndReturnServerErrorsForUnexpectedFailures() throws Exception {
        try (LocalValidatorFactoryBean validator = validator()) {
            MockMvc client = client(validator);
            MvcResult business = client.perform(get("/business")).andExpect(status().isOk()).andReturn();
            assertFailure(business.getResponse().getContentAsString(), "300001", TestBusinessError.REJECTED.errorMessage());
            MvcResult framework = client.perform(get("/framework")).andExpect(status().isInternalServerError()).andReturn();
            assertFailure(framework.getResponse().getContentAsString(), "100020", RequestError.REQUEST_INVALID.errorMessage());
            String technical = client.perform(get("/technical")).andExpect(status().isInternalServerError())
                    .andReturn().getResponse().getContentAsString();
            assertFailure(technical, RequestError.REQUEST_INVALID);
            MvcResult unexpected = client.perform(get("/unexpected")).andExpect(status().isInternalServerError()).andReturn();
            assertFailure(unexpected.getResponse().getContentAsString(), FrameworkError.INTERNAL_ERROR);
        }
    }

    @Test
    void shouldTranslateMalformedBodiesAndParameterConversionFailures() throws Exception {
        try (LocalValidatorFactoryBean validator = validator()) {
            MockMvc client = client(validator);
            MvcResult malformed = client.perform(post("/body").contentType(MediaType.APPLICATION_JSON).content("{"))
                    .andExpect(status().isBadRequest()).andReturn();
            assertFailure(malformed.getResponse().getContentAsString(), RequestError.REQUEST_MALFORMED);
            MvcResult missing = client.perform(post("/body").contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isBadRequest()).andReturn();
            assertFailure(missing.getResponse().getContentAsString(), RequestError.REQUEST_MALFORMED);
            MvcResult conversion = client.perform(get("/parameter").param("count", "not-a-number"))
                    .andExpect(status().isBadRequest()).andReturn();
            assertFailure(conversion.getResponse().getContentAsString(), RequestError.REQUEST_INVALID);
        }
    }

    @Test
    void shouldPreserveProtocolStatusesAndHeaders() throws Exception {
        try (LocalValidatorFactoryBean validator = validator()) {
            MockMvc client = client(validator);
            MvcResult method = client.perform(get("/body")).andExpect(status().isMethodNotAllowed())
                    .andExpect(header().string(HttpHeaders.ALLOW, "POST")).andReturn();
            assertFailure(method.getResponse().getContentAsString(), RequestError.REQUEST_REJECTED);
            MvcResult media = client.perform(post("/body").contentType(MediaType.TEXT_PLAIN).content("value"))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(header().string(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)).andReturn();
            assertFailure(media.getResponse().getContentAsString(), RequestError.REQUEST_REJECTED);
            MvcResult explicit = client.perform(get("/explicit-status")).andExpect(status().isTooManyRequests())
                    .andExpect(header().string(HttpHeaders.RETRY_AFTER, "7")).andReturn();
            assertFailure(explicit.getResponse().getContentAsString(), RequestError.REQUEST_REJECTED);
            MvcResult unavailable = client.perform(get("/unavailable")).andExpect(status().isServiceUnavailable())
                    .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2")).andReturn();
            assertFailure(unavailable.getResponse().getContentAsString(), FrameworkError.INTERNAL_ERROR);
        }
    }

    @Test
    void shouldDistinguishInvalidInputsFromInvalidReturnValues() throws Exception {
        try (LocalValidatorFactoryBean validator = validator()) {
            MockMvc client = client(validator);
            MvcResult body = client.perform(post("/body").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                    .andExpect(status().isBadRequest()).andReturn();
            assertFailure(body.getResponse().getContentAsString(), RequestError.REQUEST_INVALID);
            MvcResult parameter = client.perform(get("/parameter").param("count", "0"))
                    .andExpect(status().isBadRequest()).andReturn();
            assertFailure(parameter.getResponse().getContentAsString(), RequestError.REQUEST_INVALID);
            MvcResult returned = client.perform(get("/invalid-return")).andExpect(status().isInternalServerError()).andReturn();
            assertFailure(returned.getResponse().getContentAsString(), FrameworkError.INTERNAL_ERROR);
        }
    }

    private static MockMvc client(LocalValidatorFactoryBean validator) {
        return MockMvcBuilders.standaloneSetup(new Controller()).setControllerAdvice(new WebMvcExceptionHandler())
                .setValidator(validator).build();
    }

    private static LocalValidatorFactoryBean validator() {
        var validator = new LocalValidatorFactoryBean();
        validator.setMessageInterpolator(new ParameterMessageInterpolator());
        validator.afterPropertiesSet();
        return validator;
    }

    private static void assertFailure(String body, Error error) throws Exception {
        assertFailure(body, error.errorCode(), error.errorMessage());
    }

    private static void assertFailure(String body, String code, String message) throws Exception {
        JsonNode json = new ObjectMapper().readTree(body);
        assertEquals(code, json.get("code").asText());
        assertEquals(message, json.get("message").asText());
        assertTrue(json.get("data").isNull());
        assertFalse(body.contains("internal detail"));
    }

    public record Payload(@NotBlank String name) { }

    @RestController
    static class Controller {
        @PostMapping(value = "/body", consumes = MediaType.APPLICATION_JSON_VALUE)
        public String body(@Valid @RequestBody Payload payload) { return payload.name(); }
        @GetMapping("/parameter")
        public String parameter(@RequestParam("count") @Min(1) int count) { return String.valueOf(count); }
        @GetMapping("/invalid-return") @NotNull
        public String invalidReturn() { return null; }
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
