package com.cloud.framework.starter.message.rabbitmq.topology;

import com.cloud.framework.starter.message.rabbitmq.internal.RabbitInitialization;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.util.CollectionUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@RequiredArgsConstructor
public class RabbitTopologyInitializer implements SmartInitializingSingleton {

    private final RabbitTopologyRegistry registry;

    private final RabbitTopologyDeclarer declarer;

    private final RabbitInitialization initialization = new RabbitInitialization();

    @Override
    public void afterSingletonsInstantiated() {
        initialize();
    }

    public void initialize() {
        Set<String> destinations = registry.destinations();
        if (!CollectionUtils.isEmpty(destinations)) {
            initialization.run(() -> {
                List<String> snapshot = new ArrayList<>(destinations);
                snapshot.forEach(RabbitTopologyRegistry::requireDestination);
                declarer.initialize();
                snapshot.forEach(declarer::declare);
            });
        }
    }
}
