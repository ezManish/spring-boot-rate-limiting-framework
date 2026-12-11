package io.github.ezmanish.trafficcontrol.spring.web.policy.update;

import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicySnapshot;

/** SPI for broadcasting policy updates across distributed instances. */
public interface PolicyUpdateBroadcaster {

  default boolean commit(
      PolicySnapshot previous,
      PolicySnapshot next,
      io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAuditEntry entry,
      String json) {
    broadcastUpdate(next, json);
    return true;
  }

  /** Publishes a new policy snapshot to all cluster nodes. */
  void broadcastUpdate(PolicySnapshot snapshot, String rawJson);
}
