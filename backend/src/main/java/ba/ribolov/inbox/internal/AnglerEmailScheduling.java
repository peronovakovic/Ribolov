package ba.ribolov.inbox.internal;

import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "ribolov.angler-email.delivery-enabled", havingValue = "true")
class AnglerEmailScheduling {
    private final AnglerEmailDelivery delivery;

    AnglerEmailScheduling(AnglerEmailDelivery delivery) { this.delivery = delivery; }

    @Scheduled(fixedDelayString = "${ribolov.angler-email.poll-interval-ms:15000}")
    void deliver() {
        for (int i = 0; i < 10; i++) {
            try {
                if (!delivery.deliverNext()) return;
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(getClass()).warn("Angler mail transaction failed. Retrying on next tick.");
                return;
            }
        }
    }
}
