package io.github.ezmanish.trafficcontrol.store.redis;

import java.time.Duration;

/** Thread-safe Circuit Breaker protecting Redis access from cascade failures (TC-063..TC-065). */
public class CircuitBreaker {

  public enum State {
    CLOSED,
    OPEN,
    HALF_OPEN
  }

  private final int failureThreshold;
  private final long openNanos;
  private final long probeNanos;
  private State state = State.CLOSED;
  private long started;
  private int failures;
  private long generation;

  public CircuitBreaker(int failureThreshold, Duration openDuration) {
    this(failureThreshold, openDuration, Duration.ZERO);
  }

  public CircuitBreaker(int failureThreshold, Duration openDuration, Duration commandTimeout) {
    if (failureThreshold <= 0) {
      throw new IllegalArgumentException("failureThreshold must be > 0");
    }
    this.failureThreshold = failureThreshold;
    openNanos = (openDuration != null ? openDuration : Duration.ofSeconds(5)).toNanos();
    probeNanos =
        Math.max(
            Math.max(1_000_000L, openNanos),
            commandTimeout == null ? 0 : commandTimeout.toNanos() * 2);
  }

  public CircuitBreaker() {
    this(5, Duration.ofSeconds(5));
  }

  public boolean allowRequest() {
    return acquire() != -1;
  }

  // Associate each store call with its admission generation. A late result from an
  // abandoned probe or pre-outage command must not decide a newer probe's outcome.
  synchronized long acquire() {
    if (state == State.CLOSED) return generation;
    long now = System.nanoTime();
    if (now - started < (state == State.OPEN ? openNanos : probeNanos)) return -1;
    started = now;
    state = State.HALF_OPEN;
    return ++generation;
  }

  public synchronized void recordSuccess() {
    recordSuccess(generation);
  }

  synchronized void recordSuccess(long ticket) {
    if (ticket != generation || state == State.OPEN) return;
    if (state == State.HALF_OPEN) reset();
    else failures = 0;
  }

  public synchronized void recordFailure() {
    recordFailure(generation);
  }

  synchronized void recordFailure(long ticket) {
    if (ticket != generation) return;
    if (state == State.HALF_OPEN || ++failures >= failureThreshold) {
      started = System.nanoTime();
      state = State.OPEN;
      generation++;
    }
  }

  public synchronized State getState() {
    return state == State.OPEN && System.nanoTime() - started >= openNanos
        ? State.HALF_OPEN
        : state;
  }

  public synchronized long getRemainingWaitMs() {
    if (state == State.CLOSED) return 0;
    long remaining = (state == State.OPEN ? openNanos : probeNanos) - (System.nanoTime() - started);
    return Math.max(0, Math.ceilDiv(remaining, 1_000_000L));
  }

  public synchronized void reset() {
    state = State.CLOSED;
    generation++;
    failures = 0;
  }
}
