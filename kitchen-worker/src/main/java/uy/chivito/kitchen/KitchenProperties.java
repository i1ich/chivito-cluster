package uy.chivito.kitchen;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param redisHost  where the order stream lives
 * @param cookName   consumer name in the group; the pod name in Kubernetes
 * @param cookCpu    CPU time burned per chivito
 * @param claimAfter a message unacknowledged this long belongs to a dead cook
 */
@ConfigurationProperties("kitchen")
public record KitchenProperties(
        @DefaultValue("localhost") String redisHost,
        @DefaultValue("6379") int redisPort,
        @DefaultValue("orders") String stream,
        @DefaultValue("kitchen") String group,
        @DefaultValue("cook-local") String cookName,
        @DefaultValue("200ms") Duration cookCpu,
        @DefaultValue("30s") Duration claimAfter) {
}
