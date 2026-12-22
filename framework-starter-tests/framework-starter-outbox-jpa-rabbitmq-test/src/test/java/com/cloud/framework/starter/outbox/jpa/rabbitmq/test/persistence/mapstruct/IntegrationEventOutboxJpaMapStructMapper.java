package com.cloud.framework.starter.outbox.jpa.rabbitmq.test.persistence.mapstruct;

import com.cloud.framework.core.mapper.MapStructConfig;
import com.cloud.framework.starter.outbox.jpa.rabbitmq.test.persistence.IntegrationEventOutboxJpaPersistenceMapper;
import com.cloud.framework.starter.outbox.jpa.rabbitmq.test.persistence.IntegrationEventOutboxDO;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(config = MapStructConfig.class)
public interface IntegrationEventOutboxJpaMapStructMapper extends IntegrationEventOutboxJpaPersistenceMapper {
    @Override
    @Mapping(target = "claimToken", ignore = true)
    IntegrationEventOutboxDO toDataObject(IntegrationEventOutboxEnvelope envelope);
}
