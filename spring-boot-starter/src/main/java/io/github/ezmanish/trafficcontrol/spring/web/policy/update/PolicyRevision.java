package io.github.ezmanish.trafficcontrol.spring.web.policy.update;

import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.*;
import io.github.ezmanish.trafficcontrol.spring.web.policy.*;
import java.util.*;

public record PolicyRevision(
    long version,
    String checksum,
    String actor,
    Map<String, PolicyConfig> policies,
    List<PathRuleConfig> rules) {
  public static PolicyRevision from(PolicySnapshot s) {
    return new PolicyRevision(
        s.version(), s.checksum(), s.updatedBy(), s.rawConfigs(), s.pathRules());
  }

  public PolicySnapshot compile(PolicyRegistry registry) {
    var candidate = registry.compileSnapshot(version, actor, policies, rules);
    if (!candidate.checksum().equals(checksum))
      throw new IllegalArgumentException("Policy revision checksum mismatch");
    return candidate;
  }
}
