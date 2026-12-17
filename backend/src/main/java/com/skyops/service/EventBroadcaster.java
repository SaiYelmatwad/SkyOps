package com.skyops.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Server-Sent Events hub that works across several service instances.
 * publish() sends the event to a Redis pub/sub channel; EVERY instance (including this one) is
 * subscribed and forwards it to the browsers connected to it. If Redis pub/sub is unreachable or
 * has no subscribers, the event is delivered to local browsers directly, so a single instance still works.
 */
@Component
public class EventBroadcaster {
    static final String CHANNEL = "skyops:events";
    private static final Logger log = LoggerFactory.getLogger(EventBroadcaster.class);

    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private final RedissonClient redisson;
    private final ObjectMapper mapper;
    private RTopic topic;
    private int listenerId = -1;

    public EventBroadcaster(RedissonClient redisson, ObjectMapper mapper) {
        this.redisson = redisson;
        this.mapper = mapper;
    }

    @PostConstruct
    public void init() {
        try {
            topic = redisson.getTopic(CHANNEL, StringCodec.INSTANCE);
            listenerId = topic.addListener(String.class, (channel, json) -> deliver(json));
        } catch (RuntimeException e) {
            topic = null;
            log.warn("Redis pub/sub unavailable, SSE will only reach this instance: {}", e.getMessage());
        }
    }

    @PreDestroy
    public void destroy() {
        if (topic == null || listenerId == -1) return;
        try {
            topic.removeListener(listenerId);
        } catch (RuntimeException e) {
            log.debug("Could not remove pub/sub listener: {}", e.getMessage());
        }
    }

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L); // no server-side timeout; browser reconnects if dropped
        register(emitter);
        return emitter;
    }

    void register(SseEmitter emitter) {
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(t -> emitters.remove(emitter));
    }

    public void publish(GateEvent event) {
        String json;
        try {
            json = mapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            log.warn("Could not serialise event: {}", e.getMessage());
            return;
        }
        try {
            if (topic != null && topic.publish(json) > 0) return; // delivered via pub/sub to every instance
        } catch (RuntimeException e) {
            log.warn("Redis pub/sub publish failed, delivering locally: {}", e.getMessage());
        }
        deliver(json);
    }

    void deliver(String json) {
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name("gate-update").data(json, MediaType.APPLICATION_JSON));
            } catch (Exception e) {
                log.debug("Dropping dead subscriber: {}", e.getMessage());
                emitters.remove(emitter);
            }
        }
    }

    public int subscriberCount() { return emitters.size(); }
}
