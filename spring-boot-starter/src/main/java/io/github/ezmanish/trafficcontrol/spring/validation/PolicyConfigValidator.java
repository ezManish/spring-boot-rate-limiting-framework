package io.github.ezmanish.trafficcontrol.spring.validation;

import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.DurationParser;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitKey;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.*;
import io.github.ezmanish.trafficcontrol.spring.web.proxy.CidrMatcher;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/** Validates TrafficControl configuration properties and policies against rules V-001..V-030. */
public class PolicyConfigValidator {

  private static final Pattern POLICY_NAME_PATTERN = Pattern.compile("^[a-z][a-z0-9-]{1,62}$");
  private static final Pattern RULE_ID_PATTERN = Pattern.compile("^[a-z0-9-]{1,32}$");
  private static final Pattern WINDOW_PATTERN = Pattern.compile("^\\d+(ms|s|m|h|d)$");
  private static final long MAX_ARITHMETIC_LIMIT = 4_000_000_000_000_000L; // 4 * 10^15
  private static final Set<RateLimitKey> VALID_COMPOSITE_COMPONENTS =
      Set.of(
          RateLimitKey.USER,
          RateLimitKey.IP,
          RateLimitKey.API_KEY,
          RateLimitKey.JWT_CLAIM,
          RateLimitKey.TENANT,
          RateLimitKey.ENDPOINT);

  private static final Set<String> TOP_LEVEL_KEYS =
      Set.of(
          "enabled",
          "strict",
          "schema-version",
          "store",
          "fail-mode",
          "fail-closed-status",
          "trusted-proxies",
          "headers",
          "local",
          "redis",
          "admin",
          "problem",
          "adaptive",
          "policies",
          "rules");
  private static final Set<String> ADAPTIVE_GLOBAL_KEYS = Set.of("enabled");
  private static final Set<String> HEADERS_KEYS = Set.of("enabled", "style");
  private static final Set<String> LOCAL_KEYS = Set.of("max-keys", "idle-ttl");
  private static final Set<String> REDIS_KEYS =
      Set.of(
          "cluster",
          "namespace",
          "url",
          "command-timeout",
          "topology-refresh-period",
          "connect-timeout",
          "username",
          "password",
          "ssl",
          "circuit-breaker");
  private static final Set<String> CIRCUIT_BREAKER_KEYS =
      Set.of("failure-threshold", "open-duration");
  private static final Set<String> ADMIN_KEYS =
      Set.of("enabled", "base-path", "role", "poll-interval");
  private static final Set<String> PROBLEM_KEYS =
      Set.of("base-uri", "expose-details", "include-instance");
  private static final Set<String> PATH_RULE_KEYS = Set.of("path", "method", "policy");
  private static final Set<String> POLICY_KEYS =
      Set.of(
          "key",
          "components",
          "api-key-header",
          "claim",
          "tenant",
          "key-resolver",
          "plan-resolver",
          "algorithm",
          "fail-mode",
          "on-missing-key",
          "rules",
          "concurrency",
          "plans",
          "adaptive");
  private static final Set<String> TENANT_KEYS = Set.of("source", "name");
  private static final Set<String> RULE_KEYS =
      Set.of("id", "algorithm", "requests", "window", "burst");
  private static final Set<String> CONCURRENCY_KEYS = Set.of("max", "wait", "lease-ttl");
  private static final Set<String> PLAN_KEYS = Set.of("requests", "window", "burst", "algorithm");
  private static final Set<String> ADAPTIVE_KEYS =
      Set.of("enabled", "min-multiplier", "target-p95", "freeze");

  public ValidationResult validate(TrafficControlProperties props) {
    return validate(props, false, null);
  }

  public ValidationResult validate(TrafficControlProperties props, boolean hasAdminSecurity) {
    return validate(props, hasAdminSecurity, null);
  }

  public ValidationResult validate(
      TrafficControlProperties props, boolean hasAdminSecurity, Environment environment) {
    ValidationResult result = new ValidationResult();
    if (props == null || !props.isEnabled()) {
      return result;
    }

    // V-024: Schema version & unknown configuration keys (strict mode by default)
    if (props.getSchemaVersion() != null && props.getSchemaVersion() != 1) {
      result.addError(
          "V-024",
          "trafficcontrol.schema-version",
          "Unsupported schema-version: " + props.getSchemaVersion() + " (expected 1)");
    }
    if (environment != null) {
      validateUnknownKeys(environment, props.isStrict(), result);
    }

    if (props.getAdmin() != null
        && props.getAdmin().getPollInterval() != null
        && props.getAdmin().getPollInterval().compareTo(Duration.ofSeconds(1)) < 0) {
      result.addWarning(
          "W-001",
          "trafficcontrol.admin.poll-interval",
          "Policy polling uses a minimum interval of 1s");
    }

    // V-027: admin.enabled requires a security filter chain on the admin path
    if (props.getAdmin() != null && props.getAdmin().isEnabled()) {
      if (!hasAdminSecurity) {
        result.addError(
            "V-027",
            "trafficcontrol.admin.enabled",
            "admin.enabled requires a SecurityFilterChain protecting the admin base path");
      }
    }

    // V-015: fail-closed-status
    int status = props.getFailClosedStatus();
    if (status != 429 && status != 503) {
      result.addError(
          "V-015",
          "trafficcontrol.fail-closed-status",
          "fail-closed-status must be 429 or 503, got: " + status);
    }

    // V-022: store must be local or redis; store: redis requires redis.url and redis.namespace
    String store = props.getStore();
    if (store != null && !"local".equalsIgnoreCase(store) && !"redis".equalsIgnoreCase(store)) {
      result.addError(
          "V-022",
          "trafficcontrol.store",
          "store must be 'local' or 'redis', got: '" + store + "'");
    }
    if ("redis".equalsIgnoreCase(store)) {
      if (props.getRedis() == null
          || props.getRedis().getUrl() == null
          || props.getRedis().getUrl().isBlank()) {
        result.addError(
            "V-022",
            "trafficcontrol.redis.url",
            "'store: redis' requires 'trafficcontrol.redis.url' to be configured");
      } else {
        validateRedisUrl(props.getRedis().getUrl(), props.getRedis().isCluster(), result);
      }
      String ns = props.getRedis() != null ? props.getRedis().getNamespace() : null;
      if (ns == null || !ns.matches("[a-zA-Z0-9_.-]{1,80}")) {
        result.addError(
            "V-022",
            "trafficcontrol.redis.namespace",
            "'store: redis' requires 'trafficcontrol.redis.namespace' matching ^[a-zA-Z0-9_.-]{1,80}$");
      }
      if (props.getRedis() != null) {
        if (props.getRedis().getCommandTimeout() != null
            && props.getRedis().getCommandTimeout().toMillis() < 1) {
          result.addError(
              "V-022",
              "trafficcontrol.redis.command-timeout",
              "redis.command-timeout must be at least 1ms");
        }
        if (props.getRedis().getConnectTimeout() != null
            && props.getRedis().getConnectTimeout().toMillis() < 1) {
          result.addError(
              "V-022",
              "trafficcontrol.redis.connect-timeout",
              "redis.connect-timeout must be at least 1ms");
        }
      }
    }

    // V-025: trusted-proxies entries are valid CIDRs
    if (props.getTrustedProxies() != null) {
      for (int i = 0; i < props.getTrustedProxies().size(); i++) {
        String cidr = props.getTrustedProxies().get(i);
        if (!CidrMatcher.isValidCidr(cidr)) {
          result.addError(
              "V-025",
              "trafficcontrol.trusted-proxies[" + i + "]",
              "'" + cidr + "' is not a valid CIDR notation");
        }
      }
    }

    // V-026: headers.style
    if (props.getHeaders() != null && props.getHeaders().getStyle() != null) {
      String style = props.getHeaders().getStyle().toUpperCase(Locale.ROOT);
      if (!Set.of("LEGACY", "IETF", "BOTH").contains(style)) {
        result.addError(
            "V-026",
            "trafficcontrol.headers.style",
            "headers.style must be LEGACY, IETF, or BOTH, got: " + style);
      }
    }

    // Validate policies
    Duration configuredRequestTimeout = resolveConfiguredRequestTimeout(environment);
    Map<String, PolicyConfig> policies = props.getPolicies();
    if (policies != null) {
      for (Map.Entry<String, PolicyConfig> entry : policies.entrySet()) {
        String policyName = entry.getKey();
        PolicyConfig policy = entry.getValue();
        validatePolicy(policyName, policy, result, configuredRequestTimeout);
      }
    }

    // Validate path rules (V-018, V-019)
    validatePathRules(props.getRules(), policies, result);

    return result;
  }

  private void validatePolicy(
      String name,
      PolicyConfig policy,
      ValidationResult result,
      Duration configuredRequestTimeout) {
    String path = "policies." + name;

    // V-001: policy name
    if (name == null || !POLICY_NAME_PATTERN.matcher(name).matches()) {
      result.addError(
          "V-001", path, "Policy name '" + name + "' must match ^[a-z][a-z0-9-]{1,62}$");
    }

    // V-002: at least one rate rule, concurrency block, or plan override; at most 8 rules
    if (policy == null) {
      result.addError("V-002", path, "Policy cannot be null");
      return;
    }
    List<RuleConfig> rules = policy.getRules() != null ? policy.getRules() : List.of();
    boolean hasConcurrency =
        policy.getConcurrency() != null && policy.getConcurrency().getMax() > 0;
    boolean hasPlans = policy.getPlans() != null && !policy.getPlans().isEmpty();
    if (rules.isEmpty() && !hasConcurrency && !hasPlans) {
      result.addError(
          "V-002", path, "Policy must define at least one rate rule or a concurrency block");
    }
    if (rules.size() > 8) {
      result.addError(
          "V-002",
          path + ".rules",
          "Policy cannot define more than 8 rate rules (got " + rules.size() + ")");
    }

    // V-016: on-missing-key
    if (policy.getOnMissingKey() == null) {
      result.addError(
          "V-016",
          path + ".on-missing-key",
          "on-missing-key must be a known value: FALLBACK_IP, ANONYMOUS, SKIP, or REJECT");
    }

    // V-014, V-029, V-030: Key validation
    RateLimitKey key = policy.getKey() != null ? policy.getKey() : RateLimitKey.USER;
    if (key == RateLimitKey.CUSTOM) {
      if (policy.getKeyResolver() == null || policy.getKeyResolver().isBlank()) {
        result.addError(
            "V-014", path + ".key-resolver", "key 'CUSTOM' requires a bean name in 'key-resolver'");
      }
    } else if (key == RateLimitKey.API_KEY) {
      if (policy.getApiKeyHeader() == null || policy.getApiKeyHeader().isBlank()) {
        result.addError(
            "V-014", path + ".api-key-header", "key 'API_KEY' requires 'api-key-header'");
      }
    } else if (key == RateLimitKey.JWT_CLAIM) {
      if (policy.getClaim() == null || policy.getClaim().isBlank()) {
        result.addError("V-014", path + ".claim", "key 'JWT_CLAIM' requires 'claim'");
      }
    } else if (key == RateLimitKey.TENANT) {
      if (policy.getTenant() == null
          || policy.getTenant().getName() == null
          || policy.getTenant().getName().isBlank()) {
        result.addError("V-030", path + ".tenant.name", "key 'TENANT' requires 'tenant.name'");
      }
      if (policy.getTenant() != null && "HEADER".equalsIgnoreCase(policy.getTenant().getSource())) {
        result.addWarning(
            "V-030",
            path + ".tenant.source",
            "tenant source HEADER is client-controlled unless set by trusted gateway");
      }
    } else if (key == RateLimitKey.COMPOSITE) {
      List<RateLimitKey> comps = policy.getComponents();
      if (comps == null || comps.size() < 2 || comps.size() > 3) {
        result.addError(
            "V-029", path + ".components", "COMPOSITE requires 2 to 3 distinct components");
      } else {
        Set<RateLimitKey> unique = new HashSet<>(comps);
        if (unique.size() != comps.size()) {
          result.addError("V-029", path + ".components", "COMPOSITE components must be distinct");
        }
        for (RateLimitKey comp : comps) {
          if (comp == null || !VALID_COMPOSITE_COMPONENTS.contains(comp)) {
            result.addError(
                "V-029", path + ".components", "Invalid component for COMPOSITE: " + comp);
          }
        }
      }
    }

    if (key != RateLimitKey.COMPOSITE
        && policy.getComponents() != null
        && !policy.getComponents().isEmpty()) {
      result.addError(
          "V-029", path + ".components", "'components' is invalid when key is not COMPOSITE");
    }

    // Validate individual rules
    Set<String> ruleIds = new HashSet<>();
    for (int i = 0; i < rules.size(); i++) {
      RuleConfig r = rules.get(i);
      String rulePath = path + ".rules[" + i + "]";
      if (r == null) result.addError("V-002", rulePath, "Rule cannot be null");
      else validateRule(r, i, rulePath, policy.getAlgorithm(), ruleIds, result);
    }

    // V-028: identical rules warning
    Algorithm defaultPolicyAlgo =
        policy.getAlgorithm() != null ? policy.getAlgorithm() : Algorithm.TOKEN_BUCKET;
    for (int i = 0; i < rules.size(); i++) {
      for (int j = i + 1; j < rules.size(); j++) {
        RuleConfig r1 = rules.get(i);
        RuleConfig r2 = rules.get(j);
        if (r1 == null || r2 == null) continue;
        Algorithm a1 = r1.getAlgorithm() != null ? r1.getAlgorithm() : defaultPolicyAlgo;
        Algorithm a2 = r2.getAlgorithm() != null ? r2.getAlgorithm() : defaultPolicyAlgo;
        long b1 = r1.getBurst() > 0 ? r1.getBurst() : r1.getRequests();
        long b2 = r2.getBurst() > 0 ? r2.getBurst() : r2.getRequests();
        Duration d1 = tryParseDuration(r1.getWindow());
        Duration d2 = tryParseDuration(r2.getWindow());
        boolean sameWindow =
            d1 != null && d2 != null
                ? d1.equals(d2)
                : Objects.equals(r1.getWindow(), r2.getWindow());
        if (a1 == a2 && r1.getRequests() == r2.getRequests() && b1 == b2 && sameWindow) {
          result.addWarning(
              "V-028",
              path,
              "Two identical rules in policy: '"
                  + (r1.getId() != null ? r1.getId() : "r" + (i + 1))
                  + "' and '"
                  + (r2.getId() != null ? r2.getId() : "r" + (j + 1))
                  + "'");
        }
      }
    }

    // V-017: plans validation
    if (policy.getPlans() != null) {
      for (Map.Entry<String, PlanConfig> pe : policy.getPlans().entrySet()) {
        String planPath = path + ".plans." + pe.getKey();
        PlanConfig p = pe.getValue();
        if (p == null) {
          result.addError("V-017", planPath, "Plan cannot be null");
          continue;
        }
        Algorithm planAlgo = p.getAlgorithm() != null ? p.getAlgorithm() : defaultPolicyAlgo;
        if (p.getRequests() < 1 || p.getRequests() > 1_000_000_000L) {
          result.addError(
              "V-017",
              planPath + ".requests",
              "Plan requests must be in 1..1,000,000,000, got: " + p.getRequests());
        }
        if (p.getBurst() < 0) {
          result.addError("V-017", planPath + ".burst", "Plan burst must be >= 1 when specified");
        }
        if (p.getBurst() > 0 && planAlgo != Algorithm.TOKEN_BUCKET && planAlgo != Algorithm.GCRA) {
          result.addError(
              "V-017",
              planPath + ".burst",
              "Plan burst is only valid for TOKEN_BUCKET and GCRA algorithms");
        }
        if (p.getWindow() == null || !WINDOW_PATTERN.matcher(p.getWindow()).matches()) {
          result.addError(
              "V-017",
              planPath + ".window",
              "'" + p.getWindow() + "' is not a valid duration format");
        } else {
          try {
            Duration w = DurationParser.parse(p.getWindow());
            long burst = p.getBurst() > 0 ? p.getBurst() : p.getRequests();
            if (io.github.ezmanish.trafficcontrol.core.api.RateRule.exceedsProductBound(
                    burst, w.toMillis())
                || io.github.ezmanish.trafficcontrol.core.api.RateRule.exceedsProductBound(
                    p.getRequests(), w.toMillis())
                || (planAlgo == Algorithm.GCRA
                    && io.github.ezmanish.trafficcontrol.core.api.RateRule.exceedsGcraBound(
                        p.getRequests(), burst, w.toMillis()))
                || (planAlgo == Algorithm.SLIDING_WINDOW_LOG && p.getRequests() > 10000)) {
              result.addError("V-017", planPath, "Plan exceeds safe algorithm bounds");
            }
            if (planAlgo == Algorithm.GCRA && p.getRequests() > w.toMillis() * 1000L) {
              result.addError("V-017", planPath, "GCRA emission interval T is less than 1us");
            }
            if (w.toMillis() < 1 || w.compareTo(Duration.ofDays(7)) > 0) {
              result.addError(
                  "V-017",
                  planPath + ".window",
                  "Plan window must be between 1ms and 7d, got: " + p.getWindow());
            }
          } catch (Exception e) {
            result.addError(
                "V-017", planPath + ".window", "Failed to parse window: " + p.getWindow());
          }
        }
      }
    }

    // V-010, V-011, V-012, V-013: Concurrency validation
    if (policy.getConcurrency() != null) {
      ConcurrencyConfig c = policy.getConcurrency();
      String cPath = path + ".concurrency";
      if (c.getMax() < 1 || c.getMax() > 100_000) {
        result.addError(
            "V-010", cPath + ".max", "concurrency.max must be in 1..100,000, got: " + c.getMax());
      }
      if (c.getWait() != null) {
        try {
          Duration waitDur = DurationParser.parse(c.getWait());
          if (waitDur.isNegative() || waitDur.compareTo(Duration.ofSeconds(30)) > 0) {
            result.addError(
                "V-013",
                cPath + ".wait",
                "concurrency.wait must be in 0..30s, got: " + c.getWait());
          }
        } catch (Exception e) {
          result.addError(
              "V-013",
              cPath + ".wait",
              "Invalid duration format for concurrency.wait: " + c.getWait());
        }
      }
      if (c.getLeaseTtl() != null) {
        try {
          Duration ttl = DurationParser.parse(c.getLeaseTtl());
          if (ttl.compareTo(Duration.ofSeconds(1)) < 0 || ttl.compareTo(Duration.ofHours(1)) > 0) {
            result.addError(
                "V-011",
                cPath + ".lease-ttl",
                "concurrency.lease-ttl must be between 1s and 1h, got: " + c.getLeaseTtl());
          } else if (configuredRequestTimeout != null
              && ttl.compareTo(configuredRequestTimeout) < 0) {
            result.addWarning(
                "V-012",
                cPath + ".lease-ttl",
                "concurrency.lease-ttl ("
                    + c.getLeaseTtl()
                    + ") is below configured server/async request timeout ("
                    + configuredRequestTimeout.toMillis()
                    + "ms)");
          }
        } catch (Exception e) {
          result.addError(
              "V-011",
              cPath + ".lease-ttl",
              "Invalid duration format for lease-ttl: " + c.getLeaseTtl());
        }
      }
    }

    // V-023: Adaptive validation
    if (policy.getAdaptive() != null && policy.getAdaptive().isEnabled()) {
      AdaptiveConfigProperties ad = policy.getAdaptive();
      String adPath = path + ".adaptive";
      if (!Double.isFinite(ad.getMinMultiplier())
          || ad.getMinMultiplier() <= 0.0
          || ad.getMinMultiplier() >= 1.0) {
        result.addError(
            "V-023",
            adPath + ".min-multiplier",
            "adaptive.min-multiplier must be in (0, 1), got: " + ad.getMinMultiplier());
      }
      if (ad.getTargetP95() == null || ad.getTargetP95().isBlank()) {
        result.addError(
            "V-023",
            adPath + ".target-p95",
            "adaptive.target-p95 is required when adaptive is enabled");
      } else {
        try {
          Duration target = DurationParser.parse(ad.getTargetP95());
          if (target.toMillis() < 1) {
            result.addError(
                "V-023",
                adPath + ".target-p95",
                "adaptive.target-p95 must be >= 1ms, got: " + ad.getTargetP95());
          }
        } catch (Exception e) {
          result.addError(
              "V-023",
              adPath + ".target-p95",
              "Invalid duration format for adaptive.target-p95: " + ad.getTargetP95());
        }
      }
    }
  }

  private void validateRule(
      RuleConfig r,
      int index,
      String rulePath,
      Algorithm defaultAlgo,
      Set<String> ruleIds,
      ValidationResult result) {
    String id = r.getId() != null ? r.getId() : "r" + (index + 1);
    if (!RULE_ID_PATTERN.matcher(id).matches()) {
      result.addError(
          "V-003", rulePath + ".id", "Rule id '" + id + "' must match ^[a-z0-9-]{1,32}$");
    }
    if (!ruleIds.add(id)) {
      result.addError("V-003", rulePath + ".id", "Duplicate rule id '" + id + "' in policy");
    }

    // V-004: requests
    if (r.getRequests() < 1 || r.getRequests() > 1_000_000_000L) {
      result.addError(
          "V-004",
          rulePath + ".requests",
          "requests must be in 1..1,000,000,000, got: " + r.getRequests());
    }

    // V-005 & V-006: window
    Duration windowDur = null;
    if (r.getWindow() == null || !WINDOW_PATTERN.matcher(r.getWindow()).matches()) {
      result.addError(
          "V-005",
          rulePath + ".window",
          "'" + r.getWindow() + "' is not a valid duration format (use ms|s|m|h|d)");
    } else {
      try {
        windowDur = DurationParser.parse(r.getWindow());
        if (windowDur.toMillis() < 1 || windowDur.compareTo(Duration.ofDays(7)) > 0) {
          result.addError(
              "V-006",
              rulePath + ".window",
              "window must be between 1ms and 7d, got: " + r.getWindow());
        }
      } catch (Exception e) {
        result.addError("V-005", rulePath + ".window", "Failed to parse window: " + r.getWindow());
      }
    }

    Algorithm algo =
        r.getAlgorithm() != null
            ? r.getAlgorithm()
            : (defaultAlgo != null ? defaultAlgo : Algorithm.TOKEN_BUCKET);
    long burst = r.getBurst() > 0 ? r.getBurst() : r.getRequests();

    // V-007: burst only for TOKEN_BUCKET/GCRA
    if (r.getBurst() < 0) {
      result.addError("V-007", rulePath + ".burst", "burst must be >= 1 when specified");
    }
    if (r.getBurst() > 0 && algo != Algorithm.TOKEN_BUCKET && algo != Algorithm.GCRA) {
      result.addError(
          "V-007", rulePath + ".burst", "burst is only valid for TOKEN_BUCKET and GCRA algorithms");
    }

    if (windowDur != null) {
      long winMs = windowDur.toMillis();
      if (io.github.ezmanish.trafficcontrol.core.api.RateRule.exceedsProductBound(burst, winMs)
          || io.github.ezmanish.trafficcontrol.core.api.RateRule.exceedsProductBound(
              r.getRequests(), winMs)) {
        result.addError(
            "V-007", rulePath, "burst * window_ms exceeds 4x10^15 integer safety bound");
      }

      // V-008: GCRA ceil(window_us / requests) >= 1
      if (algo == Algorithm.GCRA) {
        if (io.github.ezmanish.trafficcontrol.core.api.RateRule.exceedsGcraBound(
            r.getRequests(), burst, winMs)) {
          result.addError("V-008", rulePath, "GCRA burst tolerance exceeds 4x10^15 microseconds");
        }
        long winUs = winMs * 1000L;
        if (r.getRequests() > winUs) {
          result.addError("V-008", rulePath, "GCRA emission interval T is less than 1us");
        }
      }
    }

    // V-009: SLIDING_WINDOW_LOG requests <= 10,000
    if (algo == Algorithm.SLIDING_WINDOW_LOG && r.getRequests() > 10_000) {
      result.addError(
          "V-009",
          rulePath + ".requests",
          "SLIDING_WINDOW_LOG requests must be <= 10,000 to bound memory");
    }
  }

  private void validatePathRules(
      List<PathRuleConfig> pathRules, Map<String, PolicyConfig> policies, ValidationResult result) {
    if (pathRules == null) {
      return;
    }
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < pathRules.size(); i++) {
      PathRuleConfig pr = pathRules.get(i);
      String path = "rules[" + i + "]";

      if (pr == null) {
        result.addError("V-018", path, "Path rule cannot be null");
        continue;
      }
      if (pr.getPath() == null || pr.getPath().isBlank()) {
        result.addError("V-018", path + ".path", "Path pattern cannot be empty");
      }

      String method = pr.getMethod() != null ? pr.getMethod().toUpperCase(Locale.ROOT) : "*";
      String key = method + ":" + pr.getPath();
      if (!seen.add(key)) {
        result.addError(
            "V-018",
            path,
            "Duplicate path rule for method " + method + " and path " + pr.getPath());
      }

      if (pr.getPolicy() == null || policies == null || !policies.containsKey(pr.getPolicy())) {
        result.addError(
            "V-018",
            path + ".policy",
            "Path rule references unknown policy '" + pr.getPolicy() + "'");
      }
    }

    // V-019: overlapping path rules of equal specificity
    var matcher = new org.springframework.util.AntPathMatcher();
    for (int i = 0; i < pathRules.size(); i++) {
      for (int j = i + 1; j < pathRules.size(); j++) {
        PathRuleConfig r1 = pathRules.get(i);
        PathRuleConfig r2 = pathRules.get(j);
        if (r1 == null
            || r2 == null
            || r1.getPath() == null
            || r1.getPath().isBlank()
            || r2.getPath() == null
            || r2.getPath().isBlank()) {
          continue;
        }
        String m1 = r1.getMethod() != null ? r1.getMethod().toUpperCase(Locale.ROOT) : "*";
        String m2 = r2.getMethod() != null ? r2.getMethod().toUpperCase(Locale.ROOT) : "*";
        boolean methodOverlap = "*".equals(m1) || "*".equals(m2) || m1.equals(m2);
        if (!methodOverlap || (m1.equals(m2) && r1.getPath().equals(r2.getPath()))) {
          continue;
        }
        String witness = buildOverlapWitness(r1.getPath(), r2.getPath());
        if (witness != null
            && hasEqualSpecificity(r1.getPath(), r2.getPath())
            && matcher.match(r1.getPath(), witness)
            && matcher.match(r2.getPath(), witness)) {
          result.addWarning(
              "V-019",
              "rules[" + i + "]",
              "Path rule '"
                  + r1.getPath()
                  + "' ("
                  + m1
                  + ") overlaps with equal-specificity rule '"
                  + r2.getPath()
                  + "' ("
                  + m2
                  + ")");
        }
      }
    }
  }

  private static boolean hasEqualSpecificity(String p1, String p2) {
    int[] spec1 = specificityCounts(p1);
    int[] spec2 = specificityCounts(p2);
    return spec1[0] == spec2[0] && spec1[1] == spec2[1] && spec1[2] == spec2[2];
  }

  private static int[] specificityCounts(String pattern) {
    int doubleWildcards = 0;
    int singleWildcards = 0;
    int literals = 0;
    for (String seg : pattern.split("/", -1)) {
      if (seg.isEmpty()) {
        continue;
      }
      if ("**".equals(seg)) {
        doubleWildcards++;
      } else if ("*".equals(seg)
          || (seg.startsWith("{") && seg.endsWith("}"))
          || seg.contains("*")
          || seg.contains("?")) {
        singleWildcards++;
      } else {
        literals++;
      }
    }
    return new int[] {doubleWildcards, singleWildcards, literals};
  }

  private static String buildOverlapWitness(String p1, String p2) {
    if (p1.equals(p2)) {
      return p1.replace("**", "a/b").replace("*", "x").replaceAll("\\{[^/]+}", "v");
    }
    String[] s1 = p1.split("/", -1);
    String[] s2 = p2.split("/", -1);
    if (s1.length != s2.length) {
      return null;
    }
    List<String> witness = new ArrayList<>(s1.length);
    for (int i = 0; i < s1.length; i++) {
      String a = s1[i];
      String b = s2[i];
      boolean wildA = "**".equals(a) || "*".equals(a) || (a.startsWith("{") && a.endsWith("}"));
      boolean wildB = "**".equals(b) || "*".equals(b) || (b.startsWith("{") && b.endsWith("}"));
      if (a.equals(b)) {
        witness.add(wildA ? "x" : a);
      } else if (!wildA && !wildB) {
        return null;
      } else if (wildA && !wildB) {
        witness.add(b);
      } else if (wildB && !wildA) {
        witness.add(a);
      } else {
        witness.add("x");
      }
    }
    return String.join("/", witness);
  }

  private static Duration tryParseDuration(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return DurationParser.parse(raw);
    } catch (Exception ignored) {
      return null;
    }
  }

  private static Duration resolveConfiguredRequestTimeout(Environment environment) {
    if (environment == null) {
      return null;
    }
    Duration maxTimeout = null;
    for (String key :
        new String[] {"spring.mvc.async.request-timeout", "server.tomcat.connection-timeout"}) {
      String val = environment.getProperty(key);
      if (val == null || val.isBlank()) {
        continue;
      }
      try {
        Duration d = org.springframework.boot.convert.DurationStyle.detectAndParse(val.trim());
        if (d.toMillis() > 0 && (maxTimeout == null || d.compareTo(maxTimeout) > 0)) {
          maxTimeout = d;
        }
      } catch (Exception ignored) {
        // Ignore unparseable Spring properties here
      }
    }
    return maxTimeout;
  }

  private static void validateRedisUrl(String url, boolean cluster, ValidationResult result) {
    String[] rawSeeds = cluster ? url.split(",", -1) : new String[] {url};
    for (String rawSeed : rawSeeds) {
      String seed = rawSeed.trim();
      if (seed.isEmpty()) {
        result.addError(
            "V-022",
            "trafficcontrol.redis.url",
            "trafficcontrol.redis.url contains an empty cluster seed entry");
        return;
      }
      try {
        java.net.URI uri = java.net.URI.create(seed);
        String scheme = uri.getScheme();
        if (scheme == null
            || (!"redis".equalsIgnoreCase(scheme)
                && !"rediss".equalsIgnoreCase(scheme)
                && !"redis-socket".equalsIgnoreCase(scheme))) {
          result.addError(
              "V-022",
              "trafficcontrol.redis.url",
              "trafficcontrol.redis.url must use redis:// or rediss:// scheme, got: '"
                  + seed
                  + "'");
          return;
        }
        if ((!"redis-socket".equalsIgnoreCase(scheme))
            && (uri.getHost() == null || uri.getHost().isBlank())) {
          result.addError(
              "V-022",
              "trafficcontrol.redis.url",
              "trafficcontrol.redis.url must specify a host, got: '" + seed + "'");
          return;
        }
      } catch (IllegalArgumentException e) {
        result.addError(
            "V-022",
            "trafficcontrol.redis.url",
            "Invalid trafficcontrol.redis.url '" + seed + "': " + e.getMessage());
        return;
      }
    }
  }

  public void validateClass(
      Class<?> clazz, Map<String, PolicyConfig> policies, ValidationResult result) {
    if (clazz == null) {
      return;
    }
    boolean hasLimit =
        clazz.isAnnotationPresent(
            io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit.class);
    boolean hasPolicy =
        clazz.isAnnotationPresent(
            io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy.class);

    // V-021: @RateLimit and @RateLimitPolicy on the same element
    if (hasLimit && hasPolicy) {
      result.addError(
          "V-021",
          clazz.getName(),
          "@RateLimit and @RateLimitPolicy cannot both be present on the same element");
    }

    // V-020: named policy exists
    if (hasPolicy) {
      String policyName =
          clazz
              .getAnnotation(
                  io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy.class)
              .value();
      if (policies == null || !policies.containsKey(policyName)) {
        String suggestion =
            findClosestMatch(policyName, policies != null ? policies.keySet() : Set.of());
        String hint = suggestion != null ? " (did you mean '" + suggestion + "'?)" : "";
        result.addError(
            "V-020",
            "@RateLimitPolicy(\"" + policyName + "\") on " + clazz.getSimpleName(),
            "unknown policy" + hint);
      }
    }

    if (hasLimit) {
      validateRateLimitAnnotation(
          clazz.getAnnotation(io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit.class),
          "@RateLimit on " + clazz.getSimpleName(),
          result);
    }
  }

  public void validateMethod(
      java.lang.reflect.Method method,
      Class<?> targetClass,
      Map<String, PolicyConfig> policies,
      ValidationResult result) {
    if (method == null) {
      return;
    }
    boolean hasLimit =
        method.isAnnotationPresent(
            io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit.class);
    boolean hasPolicy =
        method.isAnnotationPresent(
            io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy.class);

    // V-021: @RateLimit and @RateLimitPolicy on the same element
    if (hasLimit && hasPolicy) {
      result.addError(
          "V-021",
          targetClass.getSimpleName() + "#" + method.getName(),
          "@RateLimit and @RateLimitPolicy cannot both be present on the same element");
    }

    // V-020: named policy exists
    if (hasPolicy) {
      String policyName =
          method
              .getAnnotation(
                  io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy.class)
              .value();
      if (policies == null || !policies.containsKey(policyName)) {
        String suggestion =
            findClosestMatch(policyName, policies != null ? policies.keySet() : Set.of());
        String hint = suggestion != null ? " (did you mean '" + suggestion + "'?)" : "";
        result.addError(
            "V-020",
            "@RateLimitPolicy(\""
                + policyName
                + "\") on "
                + targetClass.getSimpleName()
                + "#"
                + method.getName(),
            "unknown policy" + hint);
      }
    }

    if (hasLimit) {
      validateRateLimitAnnotation(
          method.getAnnotation(io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit.class),
          "@RateLimit on " + targetClass.getSimpleName() + "#" + method.getName(),
          result);
    }
  }

  private void validateRateLimitAnnotation(
      io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit rl,
      String location,
      ValidationResult result) {
    if (rl.onFailure() != null && !rl.onFailure().isBlank()) {
      String fm = rl.onFailure().trim().toUpperCase(Locale.ROOT);
      if (!"FAIL_OPEN".equals(fm) && !"FAIL_CLOSED".equals(fm)) {
        result.addError(
            "V-015", location + ".onFailure", "onFailure must be FAIL_OPEN or FAIL_CLOSED");
      }
    }

    if (rl.keyExpression() != null && !rl.keyExpression().isBlank()) {
      try {
        new org.springframework.expression.spel.standard.SpelExpressionParser()
            .parseExpression(rl.keyExpression());
      } catch (Exception e) {
        result.addError(
            "V-014", location + ".keyExpression", "Invalid SpEL keyExpression: " + e.getMessage());
      }
    } else if (rl.key() == RateLimitKey.CUSTOM
        && (rl.keyResolver() == null || rl.keyResolver().isBlank())) {
      result.addError(
          "V-014",
          location + ".keyResolver",
          "key 'CUSTOM' requires 'keyResolver' or 'keyExpression'");
    } else if (rl.key() == RateLimitKey.COMPOSITE) {
      RateLimitKey[] comps = rl.components();
      if (comps.length < 2 || comps.length > 3) {
        result.addError(
            "V-029", location + ".components", "COMPOSITE requires 2 to 3 distinct components");
      } else {
        Set<RateLimitKey> unique = new HashSet<>(Arrays.asList(comps));
        if (unique.size() != comps.length) {
          result.addError(
              "V-029", location + ".components", "COMPOSITE components must be distinct");
        }
        for (RateLimitKey comp : comps) {
          if (comp == null || !VALID_COMPOSITE_COMPONENTS.contains(comp)) {
            result.addError(
                "V-029", location + ".components", "Invalid component for COMPOSITE: " + comp);
          }
        }
      }
    }

    Set<String> ruleIds = new HashSet<>();
    if (rl.rules() != null && rl.rules().length > 0) {
      if (rl.rules().length > 8) {
        result.addError("V-002", location + ".rules", "Cannot define more than 8 rate rules");
      }
      for (int i = 0; i < rl.rules().length; i++) {
        var lim = rl.rules()[i];
        RuleConfig rc = new RuleConfig();
        rc.setId(lim.id() != null && !lim.id().isBlank() ? lim.id() : "r" + (i + 1));
        rc.setAlgorithm(lim.algorithm());
        rc.setRequests(lim.requests());
        rc.setWindow(lim.window());
        rc.setBurst(lim.burst());
        validateRule(rc, i, location + ".rules[" + i + "]", rl.algorithm(), ruleIds, result);
      }
    } else {
      RuleConfig rc = new RuleConfig();
      rc.setId("r1");
      rc.setAlgorithm(rl.algorithm());
      rc.setRequests(rl.requests());
      rc.setWindow(rl.window());
      rc.setBurst(rl.burst());
      validateRule(rc, 0, location, rl.algorithm(), ruleIds, result);
    }
  }

  private void validateUnknownKeys(
      Environment environment, boolean strict, ValidationResult result) {
    if (!(environment instanceof ConfigurableEnvironment configurable)) {
      return;
    }
    Set<String> unknown = new LinkedHashSet<>();
    for (PropertySource<?> ps : configurable.getPropertySources()) {
      if (ps instanceof SystemEnvironmentPropertySource
          || !(ps instanceof EnumerablePropertySource<?> eps)) {
        continue;
      }
      boolean isSystemProperties =
          StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME.equals(ps.getName());
      for (String rawName : eps.getPropertyNames()) {
        if (rawName != null && rawName.startsWith("trafficcontrol.")) {
          if (isSystemProperties && "trafficcontrol.version".equals(rawName)) {
            continue;
          }
          if (!isKnownTrafficControlKey(rawName)) {
            unknown.add(rawName);
          }
        }
      }
    }
    for (String propName : unknown) {
      String hint = suggestKeyHint(propName);
      String message = "Unknown configuration key '" + propName + "'" + hint;
      if (strict) {
        result.addError("V-024", propName, message);
      } else {
        result.addWarning("V-024", propName, message);
      }
    }
  }

  private boolean isKnownTrafficControlKey(String fullKey) {
    String rest = fullKey.substring("trafficcontrol.".length());
    List<String> rawSegments = splitOutsideBrackets(rest);
    if (rawSegments.isEmpty()) {
      return false;
    }
    String s0 = normalizeSegment(rawSegments.get(0));
    if (s0 == null || !TOP_LEVEL_KEYS.contains(s0)) {
      return false;
    }
    if (rawSegments.size() == 1) {
      return true;
    }
    String s1 = normalizeSegment(rawSegments.get(1));
    return switch (s0) {
      case "headers" -> rawSegments.size() == 2 && s1 != null && HEADERS_KEYS.contains(s1);
      case "local" -> rawSegments.size() == 2 && s1 != null && LOCAL_KEYS.contains(s1);
      case "admin" -> rawSegments.size() == 2 && s1 != null && ADMIN_KEYS.contains(s1);
      case "problem" -> rawSegments.size() == 2 && s1 != null && PROBLEM_KEYS.contains(s1);
      case "adaptive" -> rawSegments.size() == 2 && s1 != null && ADAPTIVE_GLOBAL_KEYS.contains(s1);
      case "rules" ->
          hasNumericIndex(rawSegments.get(0))
              && rawSegments.size() == 2
              && s1 != null
              && PATH_RULE_KEYS.contains(s1);
      case "redis" -> validateRedisKey(rawSegments, s1);
      case "policies" -> validatePolicyPropertyKey(rawSegments);
      default -> false;
    };
  }

  private boolean validateRedisKey(List<String> rawSegments, String s1) {
    if (s1 == null || !REDIS_KEYS.contains(s1)) {
      return false;
    }
    if (rawSegments.size() == 2) {
      return true;
    }
    if ("circuit-breaker".equals(s1) && rawSegments.size() == 3) {
      String s2 = normalizeSegment(rawSegments.get(2));
      return s2 != null && CIRCUIT_BREAKER_KEYS.contains(s2);
    }
    return false;
  }

  private boolean validatePolicyPropertyKey(List<String> rawSegments) {
    if (rawSegments.size() == 2) {
      return true;
    }
    String field = normalizeSegment(rawSegments.get(2));
    if (field == null || !POLICY_KEYS.contains(field)) {
      return false;
    }
    if (rawSegments.size() == 3) {
      return true;
    }
    String nested = normalizeSegment(rawSegments.get(3));
    return switch (field) {
      case "tenant" -> rawSegments.size() == 4 && nested != null && TENANT_KEYS.contains(nested);
      case "rules" ->
          hasNumericIndex(rawSegments.get(2))
              && rawSegments.size() == 4
              && nested != null
              && RULE_KEYS.contains(nested);
      case "concurrency" ->
          rawSegments.size() == 4 && nested != null && CONCURRENCY_KEYS.contains(nested);
      case "adaptive" ->
          rawSegments.size() == 4 && nested != null && ADAPTIVE_KEYS.contains(nested);
      case "plans" -> {
        if (rawSegments.size() == 4) {
          yield true;
        }
        if (rawSegments.size() == 5) {
          String planField = normalizeSegment(rawSegments.get(4));
          yield planField != null && PLAN_KEYS.contains(planField);
        }
        yield false;
      }
      default -> false;
    };
  }

  private String suggestKeyHint(String fullKey) {
    List<String> segs = splitOutsideBrackets(fullKey.substring("trafficcontrol.".length()));
    if (segs.isEmpty()) {
      return "";
    }
    String last = normalizeSegment(segs.get(segs.size() - 1));
    if (last == null) {
      return "";
    }
    Set<String> candidates = TOP_LEVEL_KEYS;
    String s0 = normalizeSegment(segs.get(0));
    if (segs.size() >= 2 && "policies".equals(s0)) {
      if (segs.size() == 3) {
        candidates = POLICY_KEYS;
      } else if (segs.size() == 4) {
        String pField = normalizeSegment(segs.get(2));
        if ("rules".equals(pField)) candidates = RULE_KEYS;
        else if ("concurrency".equals(pField)) candidates = CONCURRENCY_KEYS;
        else if ("tenant".equals(pField)) candidates = TENANT_KEYS;
        else if ("adaptive".equals(pField)) candidates = ADAPTIVE_KEYS;
      } else if (segs.size() == 5 && "plans".equals(normalizeSegment(segs.get(2)))) {
        candidates = PLAN_KEYS;
      }
    } else if (segs.size() == 2 && "redis".equals(s0)) {
      candidates = REDIS_KEYS;
    } else if (segs.size() == 2 && "headers".equals(s0)) {
      candidates = HEADERS_KEYS;
    } else if (segs.size() == 2 && "local".equals(s0)) {
      candidates = LOCAL_KEYS;
    } else if (segs.size() == 2 && "admin".equals(s0)) {
      candidates = ADMIN_KEYS;
    } else if (segs.size() == 2 && "problem".equals(s0)) {
      candidates = PROBLEM_KEYS;
    } else if (segs.size() == 2 && "adaptive".equals(s0)) {
      candidates = ADAPTIVE_GLOBAL_KEYS;
    }
    if ("on-failure".equals(last)) {
      return " (did you mean 'fail-mode'?)";
    }
    String match = findClosestMatch(last, candidates);
    return match != null ? " (did you mean '" + match + "'?)" : "";
  }

  private static List<String> splitOutsideBrackets(String input) {
    List<String> parts = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    int depth = 0;
    for (int i = 0; i < input.length(); i++) {
      char c = input.charAt(i);
      if (c == '[') {
        depth++;
        current.append(c);
      } else if (c == ']') {
        if (depth > 0) depth--;
        current.append(c);
      } else if (c == '.' && depth == 0) {
        if (!current.isEmpty()) {
          parts.add(current.toString());
          current.setLength(0);
        }
      } else {
        current.append(c);
      }
    }
    if (!current.isEmpty()) {
      parts.add(current.toString());
    }
    return parts;
  }

  private static boolean hasNumericIndex(String rawSegment) {
    return rawSegment.matches("^.+\\[\\d+\\]$");
  }

  private static String normalizeSegment(String rawSegment) {
    if (rawSegment == null || rawSegment.isBlank()) {
      return null;
    }
    String stripped = rawSegment.replaceAll("\\[\\d+\\]$", "");
    if (stripped.indexOf('[') >= 0 || stripped.indexOf(']') >= 0) {
      return null;
    }
    return stripped.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
  }

  private String findClosestMatch(String input, Set<String> candidates) {
    if (input == null || candidates == null || candidates.isEmpty()) {
      return null;
    }
    String bestMatch = null;
    int minDistance = Integer.MAX_VALUE;
    for (String candidate : candidates) {
      int dist =
          levenshteinDistance(input.toLowerCase(Locale.ROOT), candidate.toLowerCase(Locale.ROOT));
      if (dist < minDistance && dist <= 3) {
        minDistance = dist;
        bestMatch = candidate;
      }
    }
    return bestMatch;
  }

  private int levenshteinDistance(String s1, String s2) {
    int[] prev = new int[s2.length() + 1];
    for (int j = 0; j <= s2.length(); j++) {
      prev[j] = j;
    }
    for (int i = 1; i <= s1.length(); i++) {
      int[] curr = new int[s2.length() + 1];
      curr[0] = i;
      for (int j = 1; j <= s2.length(); j++) {
        int cost = (s1.charAt(i - 1) == s2.charAt(j - 1)) ? 0 : 1;
        curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
      }
      prev = curr;
    }
    return prev[s2.length()];
  }
}
