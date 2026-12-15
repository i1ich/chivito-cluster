package uy.chivito.orderapi;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The order book, kept in PostgreSQL. */
@Repository
public class OrderRepository {

    private final JdbcClient jdbc;

    public OrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Order save(Order order) {
        jdbc.sql("""
                INSERT INTO orders (id, item, quantity, total, currency, status, created_at, queued_at)
                VALUES (:id, :item, :quantity, :total, :currency, :status, :createdAt, :createdAt)
                """)
                .param("id", order.id())
                .param("item", order.item())
                .param("quantity", order.quantity())
                .param("total", order.total())
                .param("currency", order.currency())
                .param("status", order.status().name())
                .param("createdAt", Timestamp.from(order.createdAt()))
                .update();
        return order;
    }

    public Optional<Order> find(UUID id) {
        return jdbc.sql("SELECT * FROM orders WHERE id = :id")
                .param("id", id)
                .query(OrderRepository::map)
                .optional();
    }

    /**
     * Marks up to {@code limit} stuck orders as queued again, and returns their ids:
     * RECEIVED for longer than {@code receivedSeconds}, or COOKING for longer than
     * {@code cookingSeconds}. SKIP LOCKED lets every order-api replica run this job
     * without queueing an order twice.
     */
    public List<UUID> claimStuck(int receivedSeconds, int cookingSeconds, int limit) {
        return jdbc.sql("""
                UPDATE orders SET queued_at = now()
                WHERE id IN (
                    SELECT id FROM orders
                    WHERE (status = 'RECEIVED'
                      -- NULL: saved by an older order-api during a rolling update
                      AND coalesce(queued_at, created_at) < now() - make_interval(secs => :receivedSeconds))
                    OR (status = 'COOKING'
                      -- The later of the two, so an order just queued again is not queued twice
                      AND greatest(cooking_started_at, queued_at) < now() - make_interval(secs => :cookingSeconds))
                    ORDER BY coalesce(queued_at, created_at)
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED)
                RETURNING id
                """)
                .param("receivedSeconds", receivedSeconds)
                .param("cookingSeconds", cookingSeconds)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    static Order map(ResultSet rs, int row) throws SQLException {
        return new Order(
                rs.getObject("id", UUID.class),
                rs.getString("item"),
                rs.getInt("quantity"),
                rs.getBigDecimal("total"),
                rs.getString("currency"),
                Order.Status.valueOf(rs.getString("status")),
                instant(rs, "created_at"),
                instant(rs, "ready_at"),
                rs.getString("cooked_by"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
