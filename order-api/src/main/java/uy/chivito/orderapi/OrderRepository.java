package uy.chivito.orderapi;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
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
                INSERT INTO orders (id, item, quantity, total, currency, status, created_at)
                VALUES (:id, :item, :quantity, :total, :currency, :status, :createdAt)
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
