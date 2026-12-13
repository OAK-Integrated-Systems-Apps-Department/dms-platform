package com.oak.dms.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Queue;

import static org.assertj.core.api.Assertions.assertThat;

/** OBS-3: user.* outbox events now have a bound (bounded) queue, so they are routable instead of retried until expiry. */
class RabbitMqConfigUserEventsTest {

    private final RabbitMqConfig config = new RabbitMqConfig();

    @Test
    void userCreatedRoutesToBoundedQueue() {
        Queue queue = config.userEventsQueue();
        Binding binding = config.userEventsBinding(queue, config.dmsEventsExchange());

        assertThat(binding.getRoutingKey()).isEqualTo("user.#");
        assertThat(binding.getExchange()).isEqualTo(RabbitMqConfig.DMS_EVENTS_EXCHANGE);
        assertThat(queue.isDurable()).isTrue();
        assertThat(queue.getArguments()).containsEntry("x-max-length", 10_000).containsEntry("x-overflow", "drop-head");
    }
}
