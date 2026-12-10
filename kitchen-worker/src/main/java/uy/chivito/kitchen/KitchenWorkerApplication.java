package uy.chivito.kitchen;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** The cook. Pulls orders from the Redis stream starting in Evening 2; for now it only reports health. */
@SpringBootApplication
public class KitchenWorkerApplication {
    public static void main(String[] args) {
        SpringApplication.run(KitchenWorkerApplication.class, args);
    }
}
