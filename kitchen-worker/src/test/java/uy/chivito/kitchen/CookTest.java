package uy.chivito.kitchen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.sync.RedisCommands;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {"kitchen.cook-name=cook-test", "kitchen.claim-after=1s",
        "management.endpoint.health.show-components=always"})
@AutoConfigureMockMvc
@Testcontainers
class CookTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17.12-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7.4.12-alpine").withExposedPorts(6379);

    static RedisClient client;
    static RedisCommands<String, String> commands;

    @DynamicPropertySource
    static void kitchen(DynamicPropertyRegistry registry) {
        registry.add("kitchen.redis-host", redis::getHost);
        registry.add("kitchen.redis-port", () -> redis.getMappedPort(6379));
        // The schema belongs to order-api; the tests apply its migrations
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("filesystem:../order-api/src/main/resources/db/migration")
                .load().migrate();
    }

    @BeforeAll
    static void connect() {
        client = RedisClient.create("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
        commands = client.connect().sync();
    }

    @AfterAll
    static void disconnect() {
        client.shutdown();
    }

    @Autowired JdbcClient jdbc;
    @Autowired OrderBook orders;
    @Autowired MockMvc mvc;

    @Test
    void orderBecomesReadyAndIsAcknowledged() {
        var id = newOrder();
        commands.xadd("orders", Map.of("orderId", id.toString()));

        await().atMost(Duration.ofSeconds(15)).until(() -> status(id).equals("READY"));
        await().atMost(Duration.ofSeconds(5)).until(() -> commands.xpending("orders", "kitchen").getCount() == 0);
        assertThat(cookedBy(id)).isEqualTo("cook-test");
    }

    @Test
    void orderLeftByADeadCookIsTakenOver() {
        var id = newOrder();
        await().atMost(Duration.ofSeconds(15)).until(() -> !commands.xinfoGroups("orders").isEmpty());
        // Add the order and hand it to "dead-cook" in one atomic script, so the
        // real cook cannot take it first. dead-cook then never acknowledges it.
        commands.eval("""
                redis.call('XADD', 'orders', '*', 'orderId', ARGV[1])
                redis.call('XREADGROUP', 'GROUP', 'kitchen', 'dead-cook', 'COUNT', 1, 'STREAMS', 'orders', '>')
                return 'OK'
                """, ScriptOutputType.STATUS, new String[0], id.toString());
        assertThat(commands.xpending("orders", "kitchen").getConsumerMessageCount()).containsKey("dead-cook");

        // After claim-after (1 s in this test) cook-test takes it over
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("READY"));
        assertThat(cookedBy(id)).isEqualTo("cook-test");
        await().atMost(Duration.ofSeconds(5)).until(() -> commands.xpending("orders", "kitchen").getCount() == 0);
    }

    @Test
    void malformedEntriesDoNotStopTheKitchen() {
        commands.xadd("orders", Map.of("orderId", "not-a-uuid"));
        commands.xadd("orders", Map.of("foo", "bar"));
        var id = newOrder();
        commands.xadd("orders", Map.of("orderId", id.toString()));

        await().atMost(Duration.ofSeconds(15)).until(() -> status(id).equals("READY"));
        await().atMost(Duration.ofSeconds(5)).until(() -> commands.xpending("orders", "kitchen").getCount() == 0);
    }

    @Test
    void orderQueuedTwiceIsCookedOnce() {
        var id = newOrder();
        assertThat(orders.startCooking(id, "a", false)).isEqualTo(OrderBook.Start.TAKEN);
        assertThat(orders.startCooking(id, "b", false)).isEqualTo(OrderBook.Start.BUSY);

        assertThat(orders.markReady(id, "a")).isTrue();
        var readyAt = readyAt(id);
        assertThat(orders.startCooking(id, "b", true)).isEqualTo(OrderBook.Start.DONE);
        assertThat(orders.markReady(id, "a")).isFalse();
        assertThat(readyAt(id)).isEqualTo(readyAt);
        assertThat(cookedBy(id)).isEqualTo("a");
    }

    @Test
    void slowCookCannotFinishAnOrderTakenOver() {
        var id = newOrder();
        orders.startCooking(id, "slow", false);
        assertThat(orders.startCooking(id, "b", true)).isEqualTo(OrderBook.Start.TAKEN);

        assertThat(orders.markReady(id, "slow")).isFalse();
        assertThat(status(id)).isEqualTo("COOKING");
        assertThat(orders.markReady(id, "b")).isTrue();
        assertThat(cookedBy(id)).isEqualTo("b");
    }

    /** What order-api's re-queue job sends after a cook died and Redis lost the stream. */
    @Test
    void requeuedOrderOfADeadCookIsCooked() {
        var id = newOrder();
        orders.startCooking(id, "dead-cook", false);
        commands.xadd("orders", Map.of("orderId", id.toString()));

        await().atMost(Duration.ofSeconds(15)).until(() -> status(id).equals("READY"));
        assertThat(cookedBy(id)).isEqualTo("cook-test");
        await().atMost(Duration.ofSeconds(5)).until(() -> commands.xpending("orders", "kitchen").getCount() == 0);
    }

    @Test
    void cookWithoutRedisIsNotReadyButAlive() throws Exception {
        await().atMost(Duration.ofSeconds(15)).until(() -> probe("readiness") == 200);
        var docker = redis.getDockerClient();
        docker.pauseContainerCmd(redis.getContainerId()).exec();
        try {
            await().atMost(Duration.ofSeconds(15)).until(() -> probe("readiness") == 503);
            assertThat(probe("liveness")).isEqualTo(200);
        } finally {
            docker.unpauseContainerCmd(redis.getContainerId()).exec();
        }
        await().atMost(Duration.ofSeconds(20)).until(() -> probe("readiness") == 200);
    }

    @Test
    void deadCookThreadIsNotAlive() throws Exception {
        mvc.perform(get("/actuator/health/liveness"))
                .andExpect(jsonPath("$.components.cook.status").value("UP"))
                .andExpect(jsonPath("$.components.livenessState.status").value("UP"));

        // A second cook with its own stream, whose first order kills the thread
        var props = new KitchenProperties(redis.getHost(), redis.getMappedPort(6379), "doomed", "kitchen",
                "doomed-cook", Duration.ofMillis(1), Duration.ofSeconds(30));
        var doomed = new Cook(props, new OrderBook(jdbc) {
            @Override
            Start startCooking(UUID id, String cook, boolean takeOver) {
                throw new Error("test");
            }
        }, new SimpleMeterRegistry());
        var health = new KitchenHealth().cookHealthIndicator(doomed);
        // Surefire and Awaitility would fail the test on an uncaught Error in any thread
        var surefire = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {});
        doomed.start();
        try {
            assertThat(health.health().getStatus().getCode()).isEqualTo("UP");
            commands.xadd("doomed", Map.of("orderId", UUID.randomUUID().toString()));
            await().dontCatchUncaughtExceptions().atMost(Duration.ofSeconds(10))
                    .until(() -> health.health().getStatus().getCode().equals("DOWN"));
        } finally {
            doomed.stop();
            Thread.setDefaultUncaughtExceptionHandler(surefire);
        }
    }

    private int probe(String group) throws Exception {
        return mvc.perform(get("/actuator/health/" + group)).andReturn().getResponse().getStatus();
    }

    private String readyAt(UUID id) {
        return jdbc.sql("SELECT ready_at::text FROM orders WHERE id = :id").param("id", id).query(String.class).single();
    }

    private UUID newOrder() {
        var id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO orders (id, item, quantity, total, currency, status, created_at, queued_at)
                VALUES (:id, 'chivito-al-plato', 1, 690, 'UYU', 'RECEIVED', now(), now())
                """).param("id", id).update();
        return id;
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM orders WHERE id = :id").param("id", id).query(String.class).single();
    }

    private String cookedBy(UUID id) {
        return jdbc.sql("SELECT cooked_by FROM orders WHERE id = :id").param("id", id).query(String.class).single();
    }
}
