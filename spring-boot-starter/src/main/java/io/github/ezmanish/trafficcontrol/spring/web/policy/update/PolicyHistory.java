package io.github.ezmanish.trafficcontrol.spring.web.policy.update;

import io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAuditEntry;
import java.util.List;
import java.util.Optional;

/** Authoritative revision history for a distributed policy publisher. */
public interface PolicyHistory {
  Optional<PolicyRevision> retained(long version);

  List<PolicyAuditEntry> audit(int limit);
}
