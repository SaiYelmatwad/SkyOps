package com.skyops.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skyops.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Proves events cross service instances through real Redis pub/sub. */
class EventFanOutTest extends AbstractIntegrationTest {
    @Autowired RedissonClient redisson;
    @Autowired ObjectMapper mapper;

    @Test
    void eventPublishedByOneInstance_reachesBrowsersConnectedToAnother() throws Exception {
        EventBroadcaster instanceA = new EventBroadcaster(redisson, mapper);
        EventBroadcaster instanceB = new EventBroadcaster(redisson, mapper);
        instanceA.init();
        instanceB.init();
        try {
            SseEmitter browserOnB = mock(SseEmitter.class);
            instanceB.register(browserOnB);

            instanceA.publish(new GateEvent("DELAYED", 4L, 11L));

            verify(browserOnB, timeout(3000)).send(any(SseEmitter.SseEventBuilder.class));
        } finally {
            instanceA.destroy();
            instanceB.destroy();
        }
    }
}
