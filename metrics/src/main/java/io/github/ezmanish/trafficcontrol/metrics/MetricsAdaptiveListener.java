package io.github.ezmanish.trafficcontrol.metrics;

import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveEventListener;
import io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals;
import java.util.Objects;

/** Bridges adaptive controller lifecycle events into {@link TrafficControlMetrics}. */
public class MetricsAdaptiveListener implements AdaptiveEventListener {

  private final TrafficControlMetrics metrics;

  public MetricsAdaptiveListener(TrafficControlMetrics metrics) {
    this.metrics = Objects.requireNonNull(metrics, "TrafficControlMetrics cannot be null");
  }

  @Override
  public void onSample(String policyName, AdaptiveSignals signals, double multiplier) {
    metrics.recordAdaptiveSample(policyName, signals, multiplier);
  }

  @Override
  public void onMultiplierChange(
      String policyName, double previousMultiplier, double newMultiplier, String trigger) {
    metrics.recordAdaptiveMultiplierChange(policyName, previousMultiplier, newMultiplier, trigger);
  }

  @Override
  public void onSignalError(String policyName, String reason) {
    metrics.recordAdaptiveSignalError(reason);
  }
}
