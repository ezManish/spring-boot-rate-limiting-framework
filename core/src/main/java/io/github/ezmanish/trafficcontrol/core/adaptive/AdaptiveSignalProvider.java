package io.github.ezmanish.trafficcontrol.core.adaptive;

/** Supplies the most recent host telemetry for an opted-in policy. Missing samples return null. */
@FunctionalInterface
public interface AdaptiveSignalProvider {
  AdaptiveSignals sample(String policyName);
}
