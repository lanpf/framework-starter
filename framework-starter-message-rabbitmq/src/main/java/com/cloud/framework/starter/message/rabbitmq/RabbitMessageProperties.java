package com.cloud.framework.starter.message.rabbitmq;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Getter
@Validated
@ConfigurationProperties(prefix = "framework.rabbitmq")
public class RabbitMessageProperties {

    @Valid
    private final Producer producer = new Producer();

    @Valid
    private final Consumer consumer = new Consumer();

    public enum ProducerReliabilityMode {
        TRANSACTION,
        PUBLISHER_CONFIRM
    }

    public enum ConsumerReliabilityMode {
        TRANSACTION
    }

    @Getter
    @Setter
    public static class Producer {

        private ProducerReliabilityMode reliabilityMode;

        @NotNull
        @DurationMin(millis = 1, message = "must be at least one millisecond")
        private Duration confirmTimeout = Duration.ofSeconds(5);

        /** @deprecated Validate confirmTimeout through Bean Validation. */
        @Deprecated
        public boolean isConfirmTimeoutValid() {
            return this.confirmTimeout != null && this.confirmTimeout.compareTo(Duration.ofMillis(1)) >= 0;
        }
    }

    @Getter
    @Setter
    public static class Consumer {

        private ConsumerReliabilityMode reliabilityMode;
    }
}
