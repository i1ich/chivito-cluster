package uy.chivito.orderapi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demo only (profile "demo", reached through kubectl port-forward): closes and
 * opens the truck's window. Readiness turns DOWN, so the pod leaves the Service
 * endpoints and gets no traffic, but it keeps running and is not restarted.
 */
@RestController
@Profile("demo")
class TruckWindowController {

    private static final Logger log = LoggerFactory.getLogger(TruckWindowController.class);

    private final ApplicationEventPublisher events;

    TruckWindowController(ApplicationEventPublisher events) {
        this.events = events;
    }

    @PostMapping("/truck/close")
    String close() {
        log.warn("Window closed: readiness REFUSING_TRAFFIC");
        AvailabilityChangeEvent.publish(events, this, ReadinessState.REFUSING_TRAFFIC);
        return "Window closed: this pod leaves the Service within ~10 s\n";
    }

    @PostMapping("/truck/open")
    String open() {
        log.info("Window open: readiness ACCEPTING_TRAFFIC");
        AvailabilityChangeEvent.publish(events, this, ReadinessState.ACCEPTING_TRAFFIC);
        return "Window open: this pod is back in the Service\n";
    }
}
