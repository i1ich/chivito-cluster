package uy.chivito.kitchen;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demo only (profile "demo", reached through kubectl port-forward): sets the
 * grill on fire. Liveness turns DOWN, and after 3 failed probes the kubelet
 * restarts the container. Unacknowledged orders are taken over by other cooks.
 */
@RestController
@Profile("demo")
class GrillFireController {

    private static final Logger log = LoggerFactory.getLogger(GrillFireController.class);

    private final ApplicationEventPublisher events;

    GrillFireController(ApplicationEventPublisher events) {
        this.events = events;
    }

    @PostMapping("/grill/fire")
    String fire() {
        log.error("The grill is on fire! Liveness is now BROKEN");
        AvailabilityChangeEvent.publish(events, this, LivenessState.BROKEN);
        return "Grill on fire: liveness BROKEN, expect a restart within ~30 s\n";
    }
}
