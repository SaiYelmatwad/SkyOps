package com.skyops.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.api.listener.MessageListener;
import org.redisson.client.codec.Codec;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@ExtendWith(MockitoExtension.class)
class EventBroadcasterTest {
    private static final GateEvent EVENT = new GateEvent("DELAYED", 1L, 2L);

    @Mock RedissonClient redisson;
    @Mock RTopic topic;
    EventBroadcaster hub;

    @BeforeEach
    void setUp() {
        when(redisson.getTopic(eq("skyops:events"), any(Codec.class))).thenReturn(topic);
        hub = new EventBroadcaster(redisson, new ObjectMapper());
        hub.init();
    }

    @Test
    void init_subscribesThisInstanceToTheSharedChannel() {
        verify(topic).addListener(eq(String.class), any());
    }

    @Test
    void publish_sendsThroughRedisAndDoesNotDeliverTwiceLocally() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        hub.register(emitter);
        when(topic.publish(anyString())).thenReturn(2L); // received by two instances

        hub.publish(EVENT);

        verify(topic).publish("{\"type\":\"DELAYED\",\"gateId\":1,\"assignmentId\":2}");
        verify(emitter, never()).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void publish_withNoPubSubReceivers_deliversLocally() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        hub.register(emitter);
        when(topic.publish(anyString())).thenReturn(0L);

        hub.publish(EVENT);

        verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void publish_whenRedisFails_deliversLocally() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        hub.register(emitter);
        when(topic.publish(anyString())).thenThrow(new RuntimeException("down"));

        hub.publish(EVENT);

        verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void messageFromAnotherInstance_isForwardedToLocalBrowsers() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        hub.register(emitter);
        ArgumentCaptor<MessageListener> listener = ArgumentCaptor.forClass(MessageListener.class);
        verify(topic).addListener(eq(String.class), listener.capture());

        listener.getValue().onMessage("skyops:events", "{\"type\":\"ASSIGNED\",\"gateId\":3,\"assignmentId\":9}");

        verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void deadSubscriber_isRemoved() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        doThrow(new IOException("broken pipe")).when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        hub.register(emitter);
        when(topic.publish(anyString())).thenReturn(0L);

        hub.publish(EVENT);

        assertEquals(0, hub.subscriberCount());
    }

    @Test
    void subscribe_registersEmitter() {
        assertNotNull(hub.subscribe());
        assertEquals(1, hub.subscriberCount());
    }

    @Test
    void destroy_removesListener() {
        hub.destroy();
        verify(topic).removeListener(0);
    }
}
