package io.github.ezmanish.trafficcontrol.spring.web.policy.update;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Background scheduler periodically polling Redis for policy version updates (TC-073). Ensures
 * eventual consistency even if a pub/sub network packet was dropped. Implements {@link
 * SmartLifecycle} so polling starts only after {@code SmartInitializingSingleton} startup
 * validation and reference registration have completed.
 */
public class PolicyPollScheduler implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(PolicyPollScheduler.class);

  private final RedisPolicyUpdateSubscriber subscriber;
  private final Duration pollInterval;
  private final Runnable pubSubReconnectHook;
  private ScheduledExecutorService executor;

  public PolicyPollScheduler(RedisPolicyUpdateSubscriber subscriber, Duration pollInterval) {
    this(subscriber, pollInterval, null);
  }

  public PolicyPollScheduler(
      RedisPolicyUpdateSubscriber subscriber, Duration pollInterval, Runnable pubSubReconnectHook) {
    this.subscriber = Objects.requireNonNull(subscriber, "subscriber cannot be null");
    this.pollInterval = pollInterval != null ? pollInterval : Duration.ofSeconds(30);
    this.pubSubReconnectHook = pubSubReconnectHook;
  }

  public boolean syncNow() {
    return subscriber.pollAndSync();
  }

  @Override
  public synchronized void start() {
    if (executor != null && !executor.isShutdown()) {
      return;
    }
    this.executor =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              Thread t = new Thread(r, "trafficcontrol-policy-poller");
              t.setDaemon(true);
              return t;
            });

    long intervalSec = Math.max(1, pollInterval.toSeconds());
    executor.scheduleWithFixedDelay(
        () -> {
          try {
            if (pubSubReconnectHook != null) {
              pubSubReconnectHook.run();
            }
            subscriber.pollAndSync();
          } catch (Throwable t) {
            log.warn("Error during policy poll: {}", t.getMessage());
          }
        },
        0,
        intervalSec,
        TimeUnit.SECONDS);

    log.info("Started background policy poll fallback with interval of {}s (TC-073)", intervalSec);
  }

  @Override
  public synchronized void stop() {
    if (executor != null) {
      subscriber.close();
      executor.shutdownNow();
      executor = null;
    }
  }

  @Override
  public synchronized boolean isRunning() {
    return executor != null && !executor.isShutdown();
  }
}
