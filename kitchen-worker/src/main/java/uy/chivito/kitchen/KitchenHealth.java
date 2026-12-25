package uy.chivito.kitchen;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** What the probes ask about the cook; application.yaml puts each check in its group. */
@Configuration(proxyBeanMethods = false)
class KitchenHealth {

    /** Liveness. A dead cook thread never comes back, so only a restart helps. */
    @Bean
    HealthIndicator cookHealthIndicator(Cook cook) {
        return () -> (cook.isAlive() ? Health.up() : Health.down()).build();
    }

    /** Readiness. A restart does not bring Redis back, so this is not liveness. */
    @Bean
    HealthIndicator queueHealthIndicator(Cook cook) {
        return () -> (cook.isConnected() ? Health.up() : Health.down()).build();
    }
}
