package uy.chivito.kitchen;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The worker's view of the orders table; order-api owns the schema. */
@Component
class OrderBook {

    private final JdbcClient jdbc;

    OrderBook(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** RECEIVED or COOKING (a dead cook's order) -> COOKING. False if READY or unknown. */
    boolean startCooking(UUID id, String cook) {
        return jdbc.sql("""
                UPDATE orders SET status = 'COOKING', cooking_started_at = now(), cooked_by = :cook
                WHERE id = :id AND status <> 'READY'
                """).param("id", id).param("cook", cook).update() == 1;
    }

    void markReady(UUID id) {
        jdbc.sql("UPDATE orders SET status = 'READY', ready_at = now() WHERE id = :id")
                .param("id", id).update();
    }
}
