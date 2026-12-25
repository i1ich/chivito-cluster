package uy.chivito.kitchen;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.lettuce.core.Consumer;
import io.lettuce.core.RedisBusyException;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.StreamMessage;
import io.lettuce.core.XAutoClaimArgs;
import io.lettuce.core.XGroupCreateArgs;
import io.lettuce.core.XReadArgs;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * One consumer thread per pod. Takes order ids from the stream's consumer group,
 * cooks them, and acknowledges only after the order is READY in PostgreSQL. A
 * message a dead cook never acknowledged is taken over with XAUTOCLAIM.
 */
@Component
class Cook implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(Cook.class);

    private final KitchenProperties props;
    private final OrderBook orders;
    private final Timer cookingTime;
    /** claimed: taken over with XAUTOCLAIM, so its previous cook gave up on it. */
    private record Delivery(StreamMessage<String, String> message, boolean claimed) {}

    /** Longer than the 2 s blocking read, short enough to notice a hanging Redis. */
    private static final Duration REDIS_TIMEOUT = Duration.ofSeconds(5);

    private volatile boolean running;
    private volatile boolean connected;
    private Thread thread;
    private RedisClient client;

    Cook(KitchenProperties props, OrderBook orders, MeterRegistry meters) {
        this.props = props;
        this.orders = orders;
        // Count = chivitos cooked; the histogram buckets give p95 cooking time in Grafana.
        this.cookingTime = Timer.builder("chivito.cooking")
                .description("Time from COOKING to READY for one chivito")
                .publishPercentileHistogram()
                .register(meters);
    }

    @Override
    public void start() {
        client = RedisClient.create(RedisURI.builder()
                .withHost(props.redisHost()).withPort(props.redisPort()).withTimeout(REDIS_TIMEOUT).build());
        running = true;
        thread = Thread.ofPlatform().name("cook").start(this::work);
    }

    /** Called on SIGTERM: finish the current chivito, then stop. */
    @Override
    public void stop() {
        running = false;
        try {
            thread.join(Duration.ofSeconds(10));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        client.shutdown();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** False if the thread died, for example of an OutOfMemoryError, while it should work. */
    boolean isAlive() {
        return !running || thread.isAlive();
    }

    boolean isConnected() {
        return connected;
    }

    private void work() {
        var me = Consumer.from(props.group(), props.cookName());
        while (running) {
            try (StatefulRedisConnection<String, String> connection = client.connect()) {
                var redis = connection.sync();
                createGroup(redis);
                connected = true;
                log.info("Cook {} at the grill", props.cookName());
                while (running) {
                    var delivery = nextOrder(redis, me);
                    if (delivery != null) {
                        handle(redis, delivery);
                    }
                }
            } catch (RuntimeException e) {
                connected = false;
                // Also covers NOGROUP after a Redis restart: reconnecting recreates the group
                if (running) {
                    log.warn("Kitchen problem, retrying in 2 s: {}", e.getMessage());
                    sleep(Duration.ofSeconds(2));
                }
            }
        }
    }

    /** MKSTREAM and id 0: works on an empty Redis and also picks up ids already queued. */
    private void createGroup(RedisCommands<String, String> redis) {
        try {
            redis.xgroupCreate(XReadArgs.StreamOffset.from(props.stream(), "0"), props.group(),
                    XGroupCreateArgs.Builder.mkstream());
        } catch (RedisBusyException e) {
            // BUSYGROUP: another cook created it already
        }
    }

    private Delivery nextOrder(RedisCommands<String, String> redis, Consumer<String> me) {
        // First, orders a dead cook left half done
        var claimed = redis.xautoclaim(props.stream(),
                XAutoClaimArgs.Builder.xautoclaim(me, props.claimAfter(), "0-0").count(1));
        if (!claimed.getMessages().isEmpty()) {
            var message = claimed.getMessages().getFirst();
            log.info("Took over order {} from a dead cook", message.getBody().get("orderId"));
            return new Delivery(message, true);
        }
        // Then new orders, waiting up to 2 s
        List<StreamMessage<String, String>> fresh = redis.xreadgroup(me,
                XReadArgs.Builder.block(Duration.ofSeconds(2)).count(1),
                XReadArgs.StreamOffset.lastConsumed(props.stream()));
        return fresh.isEmpty() ? null : new Delivery(fresh.getFirst(), false);
    }

    private void handle(RedisCommands<String, String> redis, Delivery delivery) {
        var message = delivery.message();
        var id = orderId(message);
        // A malformed entry can never be cooked: skip it, or it comes back forever
        if (id == null || cook(id, delivery.claimed())) {
            // Acknowledge only now: a cook that dies before this line leaves the
            // message pending, and another cook claims it.
            redis.xack(props.stream(), props.group(), message.getId());
        }
    }

    /**
     * False while another cook has this order: the same id can be queued twice. The
     * message then stays pending and comes back with XAUTOCLAIM. By that time the
     * order is READY, or its cook is dead and this one takes it over.
     */
    private boolean cook(UUID id, boolean takeOver) {
        return switch (orders.startCooking(id, props.cookName(), takeOver)) {
            case DONE -> true;
            case BUSY -> false;
            case TAKEN -> cookingTime.record(() -> {
                Grill.cook(props.cookCpu());
                return orders.markReady(id, props.cookName());
            });
        };
    }

    /** The order id, or null if the entry breaks contracts/order-queued.schema.json. */
    private static UUID orderId(StreamMessage<String, String> message) {
        var value = message.getBody().get("orderId");
        try {
            return UUID.fromString(value == null ? "" : value);
        } catch (IllegalArgumentException e) {
            log.error("Dropping malformed stream entry {}: {}", message.getId(), message.getBody());
            return null;
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
