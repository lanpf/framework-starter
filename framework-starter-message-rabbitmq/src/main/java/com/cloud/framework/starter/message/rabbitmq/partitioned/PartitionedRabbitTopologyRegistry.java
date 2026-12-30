package com.cloud.framework.starter.message.rabbitmq.partitioned;

import com.cloud.framework.starter.message.rabbitmq.topology.RabbitTopologyRegistry;

public interface PartitionedRabbitTopologyRegistry extends RabbitTopologyRegistry {

    Integer partitions(String destination);

    Integer weight(String destination);

    boolean deadLetterEnabled();
}
