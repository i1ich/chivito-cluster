package uy.chivito.kitchen;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** The kitchen: pulls order ids from the Redis stream and cooks them. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class KitchenWorkerApplication {
    public static void main(String[] args) {
        SpringApplication.run(KitchenWorkerApplication.class, args);
    }
}
