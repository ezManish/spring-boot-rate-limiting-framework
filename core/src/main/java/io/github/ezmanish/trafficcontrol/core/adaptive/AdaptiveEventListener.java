package io.github.ezmanish.trafficcontrol.core.adaptive;

/**
 * Listener for adaptive controller sampling intervals, multiplier adjustments, and signal errors.
 */
public interface AdaptiveEventListener {

  default void onSample(String policyName, AdaptiveSignals signals, double multiplier) {}

  default void onMultiplierChange(
      String policyName, double previousMultiplier, double newMultiplier, String trigger) {}

  default void onSignalError(String policyName, String reason) {}
}
