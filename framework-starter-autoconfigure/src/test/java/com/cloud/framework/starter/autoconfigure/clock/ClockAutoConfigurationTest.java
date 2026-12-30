package com.cloud.framework.starter.autoconfigure.clock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class ClockAutoConfigurationTest {
    @Test
    void shouldUseTheSystemDefaultZone() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(ClockAutoConfiguration.class)) {
            assertEquals(ZoneId.systemDefault(), context.getBean(Clock.class).getZone());
        }
    }

    @Test
    void shouldKeepTheApplicationClockAsTheOnlyClock() {
        Clock fixed = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean("applicationClock", Clock.class, () -> fixed);
            context.register(ClockAutoConfiguration.class);
            context.refresh();
            assertSame(fixed, context.getBean(Clock.class));
            assertEquals(1, context.getBeansOfType(Clock.class).size());
        }
    }
}
