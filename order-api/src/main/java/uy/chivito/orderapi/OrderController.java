package uy.chivito.orderapi;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/orders")
public class OrderController {

    public record NewOrder(@NotBlank String item, @Min(1) @Max(20) int quantity) {}

    private final TruckProperties truck;
    private static final Logger log = LoggerFactory.getLogger(OrderController.class);

    private final OrderRepository orders;
    private final KitchenQueue kitchen;

    public OrderController(TruckProperties truck, OrderRepository orders, KitchenQueue kitchen) {
        this.truck = truck;
        this.orders = orders;
        this.kitchen = kitchen;
    }

    @PostMapping
    public ResponseEntity<Order> create(@Valid @RequestBody NewOrder request) {
        var item = truck.find(request.item())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Not on the menu: " + request.item()));
        var order = orders.save(new Order(UUID.randomUUID(), item.id(), request.quantity(),
                item.price().multiply(BigDecimal.valueOf(request.quantity())), truck.currency(),
                Order.Status.RECEIVED, Instant.now(), null, null));
        try {
            kitchen.send(order.id());
        } catch (RuntimeException e) {
            // The order is saved; RequeueJob sends it once Redis is back.
            log.warn("Order {} saved but not queued: {}", order.id(), e.getMessage());
        }
        return ResponseEntity.created(URI.create("/orders/" + order.id())).body(order);
    }

    @GetMapping("/{id}")
    public Order get(@PathVariable UUID id) {
        return orders.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
