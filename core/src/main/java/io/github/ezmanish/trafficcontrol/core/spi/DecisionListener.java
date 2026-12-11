package io.github.ezmanish.trafficcontrol.core.spi;

import io.github.ezmanish.trafficcontrol.core.api.Decision;
import io.github.ezmanish.trafficcontrol.core.api.RequestContext;

/** Listener invoked upon every rate limiting decision (for metrics, auditing, and logging). */
@FunctionalInterface
public interface DecisionListener {

  default void onDecision(Decision decision, RequestContext context, long elapsedNanos) {
    onDecision(decision, context);
  }

  void onDecision(Decision decision, RequestContext context);
}
