package io.github.ezmanish.trafficcontrol.spring.web.policy;

import io.github.ezmanish.trafficcontrol.core.api.DefaultRateLimitEngine;
import io.github.ezmanish.trafficcontrol.core.api.FailMode;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.PathRuleConfig;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.PolicyConfig;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.method.HandlerMethod;

/**
 * Registry holding compiled policies and matching incoming requests against annotations and path
 * rules. Uses AtomicReference<PolicySnapshot> for zero-downtime atomic hot swaps (TR-07,
 * TC-070..TC-074).
 */
public class PolicyRegistry {

  private static final Logger log = LoggerFactory.getLogger(PolicyRegistry.class);
  private static final com.fasterxml.jackson.databind.ObjectMapper CHECKSUM_MAPPER =
      new com.fasterxml.jackson.databind.ObjectMapper()
          .enable(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
          .findAndRegisterModules();

  private final AtomicReference<PolicySnapshot> snapshotRef;
  private final Map<Method, CompiledPolicy> methodCache = new ConcurrentHashMap<>();
  private final Map<Class<?>, CompiledPolicy> classCache = new ConcurrentHashMap<>();
  private final FailMode globalFailMode;
  private final AntPathMatcher pathMatcher = new AntPathMatcher();
  private volatile RuntimeException initialCompileFailure;

  public PolicyRegistry(TrafficControlProperties properties) {
    this(properties, false);
  }

  private PolicyRegistry(TrafficControlProperties properties, boolean deferInvalidInitialCompile) {
    this.globalFailMode =
        properties.getFailMode() != null ? properties.getFailMode() : FailMode.FAIL_OPEN;
    Map<String, PolicyConfig> rawPolicies =
        properties.getPolicies() != null ? properties.getPolicies() : Map.of();
    List<PathRuleConfig> rules = properties.getRules() != null ? properties.getRules() : List.of();

    PolicySnapshot initial;
    try {
      initial = compileSnapshot(1L, "startup", rawPolicies, rules);
    } catch (RuntimeException ex) {
      if (!deferInvalidInitialCompile) {
        throw ex;
      }
      // Defer failure so startup validator reports structured V-* diagnostics instead of bean
      // errors.
      this.initialCompileFailure = ex;
      initial =
          new PolicySnapshot(
              1L, "deferred", Instant.now(), "system", Map.of(), List.of(), Map.of());
    }
    this.snapshotRef = new AtomicReference<>(initial);
  }

  /**
   * Creates a PolicyRegistry for Spring Boot auto-configuration, deferring invalid-rule compilation
   * errors so startup validation produces structured V-* diagnostics.
   */
  public static PolicyRegistry forStartup(TrafficControlProperties properties) {
    return new PolicyRegistry(properties, true);
  }

  public void ensureInitialSnapshotCompiled() {
    if (initialCompileFailure != null) {
      throw initialCompileFailure;
    }
  }

  private boolean adaptiveAvailable = true;

  public void setAdaptiveAvailable(boolean available) {
    adaptiveAvailable = available;
  }

  private java.util.Set<String> availablePlanResolvers;

  public void setAvailablePlanResolvers(Set<String> names) {
    availablePlanResolvers = Set.copyOf(names);
    if (!referencesValid(getSnapshot())) {
      var res = new io.github.ezmanish.trafficcontrol.spring.validation.ValidationResult();
      res.addError(
          "V-020",
          "trafficcontrol.policies",
          "Invalid policy reference, unavailable plan resolver, or missing AdaptiveSignalProvider");
      throw new io.github.ezmanish.trafficcontrol.spring.validation.InvalidConfigurationException(
          res);
    }
  }

  private final Set<String> referencedPolicies = ConcurrentHashMap.newKeySet();
  private volatile boolean annotationFailClosed = false;

  public void registerReferences(HandlerMethod handler) {
    RateLimitPolicy method = handler.getMethodAnnotation(RateLimitPolicy.class);
    RateLimitPolicy owner = handler.getBeanType().getAnnotation(RateLimitPolicy.class);
    if (method != null) referencedPolicies.add(method.value());
    if (owner != null) referencedPolicies.add(owner.value());
    RateLimit methodLimit = handler.getMethodAnnotation(RateLimit.class);
    RateLimit classLimit = handler.getBeanType().getAnnotation(RateLimit.class);
    if ((methodLimit != null && "FAIL_CLOSED".equalsIgnoreCase(methodLimit.onFailure().trim()))
        || (classLimit != null && "FAIL_CLOSED".equalsIgnoreCase(classLimit.onFailure().trim()))) {
      annotationFailClosed = true;
    }
  }

  public boolean hasAnyFailClosed() {
    if (globalFailMode == FailMode.FAIL_CLOSED || annotationFailClosed) {
      return true;
    }
    return snapshotRef.get().namedPolicies().values().stream()
        .anyMatch(p -> p.policy().failMode() == FailMode.FAIL_CLOSED);
  }

  public boolean referencesValid(PolicySnapshot candidate) {
    return (adaptiveAvailable
            || candidate.namedPolicies().values().stream()
                .noneMatch(p -> p.policy().adaptive().enabled()))
        && (availablePlanResolvers == null
            || candidate.namedPolicies().values().stream()
                .allMatch(
                    p ->
                        p.planResolverBean() == null
                            || availablePlanResolvers.contains(p.planResolverBean())))
        && candidate.namedPolicies().keySet().containsAll(referencedPolicies)
        && candidate.pathRules().stream()
            .allMatch(rule -> candidate.namedPolicies().containsKey(rule.getPolicy()));
  }

  private DefaultRateLimitEngine adaptiveEngine;

  /** Serialize controller lifecycle changes with publication of local and Redis snapshots. */
  public synchronized void bindAdaptiveEngine(DefaultRateLimitEngine engine) {
    adaptiveEngine = engine;
    synchronizeAdaptivePolicies(snapshotRef.get());
  }

  private void synchronizeAdaptivePolicies(PolicySnapshot snapshot) {
    if (adaptiveEngine != null) {
      adaptiveEngine.synchronizeAdaptivePolicies(
          snapshot.namedPolicies().values().stream().map(CompiledPolicy::policy).toList());
    }
  }

  public PolicySnapshot getSnapshot() {
    return snapshotRef.get();
  }

  /**
   * Atomically swaps the active snapshot if the new snapshot's version is strictly greater.
   * Monotonically increasing version check ensures stale or duplicate updates are ignored (TC-074).
   */
  public synchronized boolean updateSnapshot(PolicySnapshot newSnapshot) {
    Objects.requireNonNull(newSnapshot, "newSnapshot cannot be null");
    if (!referencesValid(newSnapshot)) {
      log.warn(
          "Ignored policy update version {} because referenced policies, plan resolvers, or adaptive signal providers are unavailable",
          newSnapshot.version());
      return false;
    }
    PolicySnapshot current = snapshotRef.get();
    if (newSnapshot.version() <= current.version()) {
      log.warn(
          "Ignored policy update with version {} because current version is {}",
          newSnapshot.version(),
          current.version());
      return false;
    }

    // Writers are serialized. Prepare the controllers before exposing the snapshot to readers.
    synchronizeAdaptivePolicies(newSnapshot);
    snapshotRef.set(newSnapshot);
    methodCache.clear();
    classCache.clear();
    log.info(
        "Successfully swapped policy snapshot to version {} (checksum={})",
        newSnapshot.version(),
        newSnapshot.checksum());
    return true;
  }

  public PolicySnapshot compileSnapshot(
      long version,
      String updatedBy,
      Map<String, PolicyConfig> policies,
      List<PathRuleConfig> pathRules) {
    Map<String, CompiledPolicy> compiled = new LinkedHashMap<>();
    if (policies != null) {
      for (Map.Entry<String, PolicyConfig> entry : policies.entrySet()) {
        CompiledPolicy cp =
            PolicyCompiler.compile(entry.getKey(), entry.getValue(), globalFailMode);
        compiled.put(entry.getKey(), cp);
      }
    }
    String checksum;
    try {
      checksum =
          PolicySnapshot.computeChecksum(
              CHECKSUM_MAPPER.writeValueAsString(
                  List.of(
                      version,
                      policies == null ? Map.of() : policies,
                      pathRules == null ? List.of() : pathRules)));
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalArgumentException("Policy content cannot be serialized", e);
    }
    return new PolicySnapshot(
        version,
        checksum,
        Instant.now(),
        updatedBy != null ? updatedBy : "system",
        compiled,
        pathRules != null ? pathRules : List.of(),
        policies != null ? policies : Map.of());
  }

  public Optional<CompiledPolicy> resolvePolicy(
      HandlerMethod handlerMethod, String requestUri, String httpMethod) {
    PolicySnapshot snapshot = snapshotRef.get();
    Method method = handlerMethod.getMethod();
    Class<?> beanType = handlerMethod.getBeanType();

    // 1. Method-level annotations (precedence 1)
    if (method.isAnnotationPresent(RateLimitPolicy.class)) {
      String policyName = method.getAnnotation(RateLimitPolicy.class).value();
      CompiledPolicy cp = snapshot.namedPolicies().get(policyName);
      if (cp != null) {
        return Optional.of(cp);
      }
      throw new IllegalArgumentException(
          "Unknown policy '" + policyName + "' referenced by @RateLimitPolicy on " + method);
    }

    if (method.isAnnotationPresent(RateLimit.class)) {
      CompiledPolicy cp =
          methodCache.computeIfAbsent(
              method,
              m ->
                  PolicyCompiler.compileFromAnnotation(
                      formatHandlerPolicyName(m),
                      m.getAnnotation(RateLimit.class),
                      globalFailMode));
      return Optional.of(cp);
    }

    // 2. Class-level annotations (precedence 2)
    if (beanType.isAnnotationPresent(RateLimitPolicy.class)) {
      String policyName = beanType.getAnnotation(RateLimitPolicy.class).value();
      CompiledPolicy cp = snapshot.namedPolicies().get(policyName);
      if (cp != null) {
        return Optional.of(cp);
      }
      throw new IllegalArgumentException(
          "Unknown policy '"
              + policyName
              + "' referenced by @RateLimitPolicy on class "
              + beanType.getName());
    }

    if (beanType.isAnnotationPresent(RateLimit.class)) {
      CompiledPolicy cp =
          classCache.computeIfAbsent(
              beanType,
              c ->
                  PolicyCompiler.compileFromAnnotation(
                      c.getName(), c.getAnnotation(RateLimit.class), globalFailMode));
      return Optional.of(cp);
    }

    // 3. Path rules (precedence 3 - most specific pattern)
    Optional<String> matchedPolicy = matchPathRule(snapshot, requestUri, httpMethod);
    if (matchedPolicy.isPresent()) {
      return Optional.ofNullable(snapshot.namedPolicies().get(matchedPolicy.get()));
    }

    return Optional.empty();
  }

  public Optional<CompiledPolicy> getNamedPolicy(String name) {
    return Optional.ofNullable(snapshotRef.get().namedPolicies().get(name));
  }

  public boolean hasPolicy(String name) {
    return snapshotRef.get().namedPolicies().containsKey(name);
  }

  public Set<String> getPolicyNames() {
    return Collections.unmodifiableSet(snapshotRef.get().namedPolicies().keySet());
  }

  private static String formatHandlerPolicyName(Method m) {
    StringBuilder sb =
        new StringBuilder(m.getDeclaringClass().getName())
            .append('#')
            .append(m.getName())
            .append('(');
    Class<?>[] params = m.getParameterTypes();
    for (int i = 0; i < params.length; i++) {
      if (i > 0) sb.append(',');
      sb.append(params[i].getSimpleName());
    }
    return sb.append(')').toString();
  }

  private Optional<String> matchPathRule(
      PolicySnapshot snapshot, String requestUri, String httpMethod) {
    List<PathRuleConfig> matchingRules = new ArrayList<>();
    for (PathRuleConfig pr : snapshot.pathRules()) {
      if (pr.getMethod() != null
          && !pr.getMethod().equalsIgnoreCase(httpMethod)
          && !pr.getMethod().equals("*")) {
        continue;
      }
      if (pathMatcher.match(pr.getPath(), requestUri)) {
        matchingRules.add(pr);
      }
    }

    if (matchingRules.isEmpty()) {
      return Optional.empty();
    }

    if (matchingRules.size() == 1) {
      return Optional.of(matchingRules.get(0).getPolicy());
    }

    // Sort by specificity
    matchingRules.sort(
        (r1, r2) ->
            pathMatcher.getPatternComparator(requestUri).compare(r1.getPath(), r2.getPath()));
    return Optional.of(matchingRules.get(0).getPolicy());
  }
}
