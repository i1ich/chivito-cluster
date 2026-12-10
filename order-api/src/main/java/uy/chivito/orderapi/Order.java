package uy.chivito.orderapi;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record Order(UUID id, String item, int quantity, BigDecimal total, String currency,
                    Status status, Instant createdAt) {

    public enum Status { RECEIVED, COOKING, READY }
}
