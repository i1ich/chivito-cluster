package uy.chivito.orderapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.GenericContainer;

@SpringBootTest(properties = "truck.requeue.every=1h")
@Import(TestcontainersConfiguration.class)
class KitchenQueueTest {

    @Autowired OrderController controller;
    @Autowired OrderRepository orders;
    @Autowired RequeueJob requeue;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcClient jdbc;
    @Autowired @Qualifier("redis") GenericContainer<?> redisContainer;

    @BeforeEach
    void clean() {
        redis.delete(KitchenQueue.STREAM);
        jdbc.sql("DELETE FROM orders").update();
    }

    @Test
    void newOrderIsAddedToTheStream() {
        var order = controller.create(new OrderController.NewOrder("chivito-al-plato", 1)).getBody();

        var entries = redis.opsForStream().range(KitchenQueue.STREAM, org.springframework.data.domain.Range.unbounded());
        assertThat(entries).hasSize(1);
        assertThat(entries.getFirst().getValue()).containsEntry("orderId", order.id().toString());
    }

    @Test
    void orderStuckInReceivedIsQueuedAgainOnce() {
        // Saved 2 minutes ago, but the id never reached Redis (crash between the two)
        var id = UUID.randomUUID();
        orders.save(new Order(id, "chivito-vegano", 1, new BigDecimal("520"), "UYU",
                Order.Status.RECEIVED, Instant.now().minus(2, ChronoUnit.MINUTES), null, null));

        requeue.requeueStuckOrders();
        requeue.requeueStuckOrders(); // the second run must not queue it again

        assertThat(redis.opsForStream().size(KitchenQueue.STREAM)).isEqualTo(1);
    }

    @Test
    void orderStuckInCookingIsQueuedAgainOnce() {
        // The cook died and Redis lost the stream, so nobody can take the order over
        cookingFor("3 minutes");

        requeue.requeueStuckOrders();
        requeue.requeueStuckOrders();

        assertThat(redis.opsForStream().size(KitchenQueue.STREAM)).isEqualTo(1);
    }

    @Test
    void orderOnTheGrillIsLeftAlone() {
        // Younger than the limit: XAUTOCLAIM may still hand it to another cook
        cookingFor("1 minute");

        requeue.requeueStuckOrders();

        assertThat(redis.opsForStream().size(KitchenQueue.STREAM)).isZero();
    }

    @Test
    void orderIsAcceptedQuicklyWhenRedisHangs() {
        var docker = redisContainer.getDockerClient();
        docker.pauseContainerCmd(redisContainer.getContainerId()).exec();
        try {
            var start = Instant.now();
            var order = controller.create(new OrderController.NewOrder("chivito-al-plato", 1)).getBody();

            assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(5));
            assertThat(orders.find(order.id())).isPresent();
        } finally {
            docker.unpauseContainerCmd(redisContainer.getContainerId()).exec();
        }
    }

    private void cookingFor(String age) {
        jdbc.sql("""
                INSERT INTO orders (id, item, quantity, total, currency, status,
                                    created_at, queued_at, cooking_started_at, cooked_by)
                SELECT gen_random_uuid(), 'chivito-vegano', 1, 520, 'UYU', 'COOKING', t, t, t, 'dead-cook'
                FROM (SELECT now() - CAST(:age AS interval) AS t) started
                """).param("age", age).update();
    }
}
