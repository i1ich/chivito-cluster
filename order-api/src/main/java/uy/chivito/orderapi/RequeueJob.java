package uy.chivito.orderapi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Safety net for a crash between "saved in PostgreSQL" and "added to the stream",
 * and for a Redis restart that loses the stream: orders still RECEIVED 60 s after
 * they were last queued go to the kitchen again. Safe, because the worker skips
 * orders that are already READY.
 */
@Component
public class RequeueJob {

    private static final Logger log = LoggerFactory.getLogger(RequeueJob.class);

    private final OrderRepository orders;
    private final KitchenQueue kitchen;

    public RequeueJob(OrderRepository orders, KitchenQueue kitchen) {
        this.orders = orders;
        this.kitchen = kitchen;
    }

    @Scheduled(fixedDelayString = "${truck.requeue.every:15s}", initialDelayString = "${truck.requeue.every:15s}")
    public void requeueStuckOrders() {
        try {
            var stuck = orders.claimStuck(60, 200);
            stuck.forEach(kitchen::send);
            if (!stuck.isEmpty()) {
                log.warn("Re-queued {} orders stuck in RECEIVED", stuck.size());
            }
        } catch (RuntimeException e) {
            log.warn("Re-queue skipped: {}", e.getMessage());
        }
    }
}
