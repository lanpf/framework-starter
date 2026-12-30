package com.cloud.framework.starter.scheduler.xxljob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class XxlJobSchedulerPropertiesTest {
    @Test
    void shouldAcceptOnlyPortsInTheBindableRange() {
        try (ValidatorFactory factory = Validation.byDefaultProvider().configure()
                .messageInterpolator(new ParameterMessageInterpolator()).buildValidatorFactory()) {
            Validator validator = factory.getValidator();
            XxlJobSchedulerProperties properties = new XxlJobSchedulerProperties();
            for (Integer port : new Integer[]{null, 0, 65536}) {
                properties.setPort(port);
                assertEquals(1, validator.validate(properties).size());
            }
            for (int port : new int[]{1, 65535}) {
                properties.setPort(port);
                assertTrue(validator.validate(properties).isEmpty());
            }
        }
    }

    @Test
    void shouldNotCreateOrRegisterAnExecutorByDefault() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(XxlJobSchedulerAutoConfiguration.class)) {
            assertTrue(context.getBeansOfType(XxlJobSpringExecutor.class).isEmpty());
        }
    }

    @Test
    void shouldRequireAdminAddressesOnlyWhenEnabled() {
        try (ValidatorFactory factory = Validation.byDefaultProvider().configure()
                .messageInterpolator(new ParameterMessageInterpolator()).buildValidatorFactory()) {
            Validator validator = factory.getValidator();
            XxlJobSchedulerProperties properties = new XxlJobSchedulerProperties();
            assertTrue(validator.validate(properties).isEmpty());
            properties.setEnabled(true);
            properties.setAdminAddresses(" ");
            assertEquals(1, validator.validate(properties).size());
            properties.setAdminAddresses("http://localhost:8080");
            assertTrue(validator.validate(properties).isEmpty());
            properties.setPort(0);
            properties.setTimeout(11);
            assertEquals(2, validator.validate(properties).size());
        }
    }
}
