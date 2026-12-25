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

    enum Start { TAKEN, BUSY, DONE }

    /**
     * Takes a RECEIVED order: TAKEN. An order already COOKING is BUSY, unless
     * {@code takeOver} says its cook is dead. DONE: READY or unknown, nothing to cook.
     */
    Start startCooking(UUID id, String cook, boolean takeOver) {
        var taken = jdbc.sql("""
                UPDATE orders SET status = 'COOKING', cooking_started_at = now(), cooked_by = :cook
                WHERE id = :id AND (status = 'RECEIVED' OR (status = 'COOKING' AND :takeOver))
                """).param("id", id).param("cook", cook).param("takeOver", takeOver).update() == 1;
        if (taken) {
            return Start.TAKEN;
        }
        var cooking = jdbc.sql("SELECT count(*) FROM orders WHERE id = :id AND status = 'COOKING'")
                .param("id", id).query(Long.class).single() == 1;
        return cooking ? Start.BUSY : Start.DONE;
    }

    /** False if another cook took the order over meanwhile: that cook finishes it. */
    boolean markReady(UUID id, String cook) {
        return jdbc.sql("""
                UPDATE orders SET status = 'READY', ready_at = now()
                WHERE id = :id AND status = 'COOKING' AND cooked_by = :cook
                """).param("id", id).param("cook", cook).update() == 1;
    }
}
