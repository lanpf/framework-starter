package com.cloud.framework.starter.message.rabbitmq.topology;

@FunctionalInterface
public interface RabbitTopologyDeclarer {

    default void initialize() {
    }

    void declare(String destination);
}
