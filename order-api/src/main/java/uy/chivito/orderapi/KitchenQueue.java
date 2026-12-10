package uy.chivito.orderapi;

import java.util.Map;
import java.util.UUID;

import org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Hands order ids to the kitchen through the Redis stream "orders". */
@Component
public class KitchenQueue {

    public static final String STREAM = "orders";
    /** Approximate cap; acknowledged entries stay in a stream until trimmed. */
    private static final long MAX_LENGTH = 100_000;

    private final StringRedisTemplate redis;

    public KitchenQueue(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void send(UUID orderId) {
        redis.opsForStream().add(
                StreamRecords.string(Map.of("orderId", orderId.toString())).withStreamKey(STREAM),
                XAddOptions.maxlen(MAX_LENGTH).approximateTrimming(true));
    }
}
