package com.cloud.framework.starter.id.cosid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloud.framework.id.LongIdGenerator;
import com.cloud.framework.kernel.error.FrameworkException;
import me.ahoo.cosid.jvm.AtomicLongGenerator;
import me.ahoo.cosid.provider.DefaultIdGeneratorProvider;
import me.ahoo.cosid.provider.IdGeneratorProvider;
import org.junit.jupiter.api.Test;

class CosIdLongIdGeneratorTest {
    @Test
    void shouldRejectMissingGeneratorNameBeforeConsultingCosId() {
        LongIdGenerator generator = new CosIdLongIdGenerator(new DefaultIdGeneratorProvider());
        for (String name : new String[] {null, "", "  "}) {
            assertEquals("100001", assertThrows(FrameworkException.class, () -> generator.nextId(name)).getErrorCode());
        }
    }

    @Test
    void shouldPropagateGeneratorFailureWithoutSwitchingIdSpaces() {
        IdGeneratorProvider provider = new DefaultIdGeneratorProvider();
        provider.setShare(new AtomicLongGenerator());
        IllegalStateException failure = new IllegalStateException("Clock moved backwards");
        provider.set("orders", () -> {
            throw failure;
        });
        LongIdGenerator generator = new CosIdIdGeneratorAutoConfiguration().longIdGenerator(provider);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> generator.nextId("orders")));
    }

    @Test
    void shouldUseIndependentNamedGeneratorsAndNeverFallBackToTheSharedOne() {
        IdGeneratorProvider provider = new DefaultIdGeneratorProvider();
        provider.setShare(new AtomicLongGenerator());
        provider.set("orders", new AtomicLongGenerator());
        provider.set("domain_event", new AtomicLongGenerator());
        LongIdGenerator generator = new CosIdIdGeneratorAutoConfiguration().longIdGenerator(provider);

        long first = generator.nextId("orders");
        assertEquals(first, generator.nextId("domain_event"));
        assertEquals(first + 1, generator.nextId("orders"));
        assertThrows(IllegalArgumentException.class, () -> generator.nextId("missing"));
    }
}
