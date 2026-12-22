package com.cloud.framework.starter.message.rabbitmq.reliability;

import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

public class LoggingReturnsCallback implements RabbitTemplate.ReturnsCallback {
    private final RabbitFailureWindow failures = new RabbitFailureWindow();

    @Override
    public void returnedMessage(ReturnedMessage returnedMessage) {
        failures.report("returned", returnedMessage.getReplyCode());
    }
}
