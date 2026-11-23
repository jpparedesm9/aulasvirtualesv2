package cloud.aulasvirtuales.lms.pagoplux.internal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Class: IntentExpiryScheduler
 *
 * Periodic trigger of {@link IntentExpiryJob}. The job always exists (tests call {@link IntentExpiryJob#run()} directly); only this bean
 * depends on {@code app.scheduling.enabled}. The trigger must not sit on the job itself: Spring's scheduling can be switched on by
 * something other than {@code SchedulingConfig} (spring-modulith-moments brings its own {@code @EnableScheduling}), and then
 * {@code app.scheduling.enabled=false} would not stop it.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class IntentExpiryScheduler {

    private final IntentExpiryJob job;

    IntentExpiryScheduler(IntentExpiryJob job) { this.job = job; }

    /**
     * Function: run
     *
     * One pass of the job every {@code app.pagoplux.expiry-delay} (5 minutes by default).
     */
    @Scheduled(fixedDelayString = "${app.pagoplux.expiry-delay:PT5M}")
    void run() { job.run(); }
}
