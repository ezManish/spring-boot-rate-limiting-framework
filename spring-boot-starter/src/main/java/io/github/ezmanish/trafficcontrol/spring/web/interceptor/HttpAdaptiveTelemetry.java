package io.github.ezmanish.trafficcontrol.spring.web.interceptor;

import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider;
import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Default {@link AdaptiveSignalProvider} collecting bounded-memory HTTP latency, 5xx error rates,
 * EWMA-smoothed inflight concurrency ratio, and JVM process CPU load (docs/21 §2).
 */
public class HttpAdaptiveTelemetry implements AdaptiveSignalProvider {

  private static final double EWMA_ALPHA = 0.3;
  private static final int SAMPLE_CAPACITY = 2048;

  private final int maxThreads;
  private final AtomicInteger inFlight = new AtomicInteger(0);
  private final OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();

  private final long[] durationSamplesMs = new long[SAMPLE_CAPACITY];
  private long totalIntervalRequests = 0;
  private long totalInterval5xx = 0;

  private double ewmaCpu = 0.0;
  private boolean hasCpuSample = false;
  private double ewmaInflightRatio = 0.0;
  private boolean hasInflightSample = false;

  public HttpAdaptiveTelemetry(int maxThreads) {
    this.maxThreads = Math.max(1, maxThreads);
  }

  public void onRequestStart() {
    inFlight.incrementAndGet();
  }

  public void onRequestComplete(int status, long durationNanos) {
    inFlight.updateAndGet(cur -> Math.max(0, cur - 1));
    long durationMs = Math.max(0L, durationNanos / 1_000_000L);
    synchronized (this) {
      totalIntervalRequests++;
      if (status >= 500) {
        totalInterval5xx++;
      }
      // Reservoir sampling gives every request in the interval equal probability.
      long index =
          totalIntervalRequests <= SAMPLE_CAPACITY
              ? totalIntervalRequests - 1
              : java.util.concurrent.ThreadLocalRandom.current().nextLong(totalIntervalRequests);
      if (index < SAMPLE_CAPACITY) durationSamplesMs[(int) index] = durationMs;
    }
  }

  @Override
  public synchronized AdaptiveSignals sample(String policyName) {
    double rawCpu = readProcessCpuLoad();
    if (rawCpu >= 0) {
      if (!hasCpuSample) {
        ewmaCpu = rawCpu;
        hasCpuSample = true;
      } else {
        ewmaCpu = EWMA_ALPHA * rawCpu + (1.0 - EWMA_ALPHA) * ewmaCpu;
      }
    }
    double rawInflightRatio = Math.min(1.0, (double) inFlight.get() / maxThreads);
    if (!hasInflightSample) {
      ewmaInflightRatio = rawInflightRatio;
      hasInflightSample = true;
    } else {
      ewmaInflightRatio = EWMA_ALPHA * rawInflightRatio + (1.0 - EWMA_ALPHA) * ewmaInflightRatio;
    }

    int count = (int) Math.min(totalIntervalRequests, SAMPLE_CAPACITY);
    double p95Ms = 0.0;
    if (count > 0) {
      long[] copy = Arrays.copyOf(durationSamplesMs, count);
      Arrays.sort(copy);
      int idx = Math.min(count - 1, (int) Math.ceil(0.95 * count) - 1);
      p95Ms = copy[Math.max(0, idx)];
    }

    // Ignore sparse error ratio (< 20 requests) per docs/21_ADAPTIVE_SPECIFICATION.md §2.
    double err5xx =
        totalIntervalRequests >= 20 ? (double) totalInterval5xx / totalIntervalRequests : 0.0;

    totalIntervalRequests = 0;
    totalInterval5xx = 0;

    return new AdaptiveSignals(ewmaCpu, ewmaInflightRatio, p95Ms, err5xx);
  }

  private double readProcessCpuLoad() {
    if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
      double load = sunOs.getProcessCpuLoad();
      if (load >= 0.0) {
        return Math.min(1.0, load);
      }
    }
    return -1.0;
  }
}
