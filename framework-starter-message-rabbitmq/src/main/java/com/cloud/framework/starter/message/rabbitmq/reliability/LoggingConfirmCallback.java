package com.cloud.framework.starter.message.rabbitmq.reliability;

import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

public class LoggingConfirmCallback implements RabbitTemplate.ConfirmCallback {
    private final RabbitFailureWindow failures = new RabbitFailureWindow();

    @Override
    public void confirm(CorrelationData correlationData, boolean ack, String cause) {
        if (!ack) {
            failures.report("nack", 0);
        }
    }
}
