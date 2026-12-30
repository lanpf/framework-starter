package com.cloud.framework.starter.autoconfigure.conversion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.convert.support.GenericConversionService;

class Jsr310ConversionAutoConfigurationTest {
    @Test
    void shouldRegisterConvertersFromStaticBeanFactory() throws NoSuchMethodException {
        var method = Jsr310ConversionAutoConfiguration.class.getMethod("jsr310ConverterRegistryPostProcessor");
        assertTrue(Modifier.isStatic(method.getModifiers()));
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(Jsr310ConversionAutoConfiguration.class);
            context.registerBean(GenericConversionService.class);
            context.refresh();
            assertInstanceOf(BeanPostProcessor.class,
                    context.getBean("jsr310ConverterRegistryPostProcessor"));
            GenericConversionService conversions = context.getBean(GenericConversionService.class);
            assertEquals(Instant.EPOCH, conversions.convert(new Date(0), Instant.class));
            assertEquals(new Date(0), conversions.convert(Instant.EPOCH, Date.class));
        }
    }
}
