package uy.chivito.orderapi;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** The menu and prices. Bound from the {@code truck.*} properties, later from a ConfigMap. */
@ConfigurationProperties("truck")
public record TruckProperties(String currency, List<MenuItem> menu) {

    public record MenuItem(String id, String name, BigDecimal price) {}

    public Optional<MenuItem> find(String id) {
        return menu.stream().filter(item -> item.id().equals(id)).findFirst();
    }
}
