package com.cloud.framework.starter.message.rabbitmq.topology;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import java.util.Set;

public interface RabbitTopologyRegistry {

    String DESTINATION_PATTERN = "^[^*#]+$";

    Set<String> destinations();

    static void requireDestination(String destination) {
        Require.satisfies(destination, value -> !value.isBlank() && value.matches(DESTINATION_PATTERN),
                () -> FrameworkException.configurationInvalid(
                        "Rabbit topology destination must be nonblank and must not contain '*' or '#'."));
    }
}
