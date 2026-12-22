package com.cloud.framework.starter.message.rabbitmq.reliability;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.ObservationView;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;

/** The publisher operation owns its message observations through the confirm wait. */
final class RabbitObservation implements AutoCloseable {
    private final List<Observation> messages = new ArrayList<>();
    private Observation operation;
    private Observation.Scope scope;
    private Throwable error;

    static RabbitObservation open(ObjectProvider<ObservationRegistry> registries, String name) {
        RabbitObservation result = new RabbitObservation();
        try {
            ObservationRegistry registry = registries.getIfUnique();
            if (registry != null && !registry.isNoop()) {
                result.operation = Observation.createNotStarted(name, registry);
                result.operation.getContext().put(RabbitObservation.class, result);
                result.operation.start();
                result.scope = result.operation.openScope();
            }
        } catch (RuntimeException unavailable) {
            // Instrumentation must never initiate or repeat a send.
        }
        return result;
    }

    static void attach(ObservationRegistry registry, Observation message) {
        ObservationView parent = registry.getCurrentObservation();
        while (parent != null) {
            RabbitObservation owner = parent.getContextView().get(RabbitObservation.class);
            if (owner != null) {
                owner.messages.add(message.start());
                return;
            }
            parent = parent.getContextView().getParentObservation();
        }
        // Direct RabbitTemplate callers do not have a framework confirm boundary.
        message.start().stop();
    }

    void failed(Throwable failure) {
        error = failure;
    }

    @Override
    public void close() {
        for (Observation message : messages) {
            finish(message, null, error);
        }
        finish(operation, scope, error);
    }

    static void finish(Observation observation, Observation.Scope scope, Throwable error) {
        if (observation == null) {
            return;
        }
        if (error != null) {
            safely(() -> observation.error(new ObservationFailure(error)));
        }
        if (scope != null) {
            safely(scope::close);
        }
        safely(observation::stop);
    }

    private static void safely(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException unavailable) {
            // Preserve the original application or broker outcome.
        }
    }

    private static final class ObservationFailure extends RuntimeException {
        ObservationFailure(Throwable failure) {
            super(failure.getClass().getName(), null, false, false);
        }
    }
}
