package ba.ribolov.permits.internal.application;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "ribolov.permit-requests.expiry-enabled", havingValue = "true")
class PermitRequestExpiryScheduling {
    private final PermitRequestExpiry expiry;
    PermitRequestExpiryScheduling(PermitRequestExpiry expiry) { this.expiry = expiry; }

    @Scheduled(fixedDelayString = "${ribolov.permit-requests.expiry-interval-ms:60000}")
    void expire() {
        for (int i = 0; i < 100; i++) {
            try {
                if (!expiry.expireNext()) return;
            } catch (RuntimeException failure) {
                // The message could name a record; the kind of the failure is enough to find it.
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Expiry of an unpaid permit request failed ({}); retry on next tick.",
                        failure.getClass().getSimpleName());
                return;
            }
        }
    }
}
