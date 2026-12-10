package uy.chivito.orderapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(properties = "truck.requeue.every=1h")
@Import(TestcontainersConfiguration.class)
class KitchenQueueTest {

    @Autowired OrderController controller;
    @Autowired OrderRepository orders;
    @Autowired RequeueJob requeue;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcClient jdbc;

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
}
