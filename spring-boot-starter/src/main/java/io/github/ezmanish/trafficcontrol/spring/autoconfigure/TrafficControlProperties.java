package io.github.ezmanish.trafficcontrol.spring.autoconfigure;

import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.FailMode;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitKey;
import io.github.ezmanish.trafficcontrol.spring.web.resolver.OnMissingKeyStrategy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration properties for TrafficControl framework (prefix: trafficcontrol). */
@ConfigurationProperties(prefix = "trafficcontrol")
public class TrafficControlProperties {

  private boolean enabled = true;
  private boolean strict = true;
  private Integer schemaVersion = 1;
  private String store = "local"; // local | redis
  private FailMode failMode = FailMode.FAIL_OPEN;
  private int failClosedStatus = 429;
  private List<String> trustedProxies = new ArrayList<>();
  private HeadersConfig headers = new HeadersConfig();
  private LocalConfig local = new LocalConfig();
  private RedisConfig redis = new RedisConfig();
  private AdminConfig admin = new AdminConfig();
  private Map<String, PolicyConfig> policies = new LinkedHashMap<>();
  private List<PathRuleConfig> rules = new ArrayList<>();
  private ProblemConfig problem = new ProblemConfig();
  private AdaptiveGlobalConfig adaptive = new AdaptiveGlobalConfig();

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public boolean isStrict() {
    return strict;
  }

  public void setStrict(boolean strict) {
    this.strict = strict;
  }

  public Integer getSchemaVersion() {
    return schemaVersion;
  }

  public void setSchemaVersion(Integer schemaVersion) {
    this.schemaVersion = schemaVersion;
  }

  public String getStore() {
    return store;
  }

  public void setStore(String store) {
    this.store = store;
  }

  public FailMode getFailMode() {
    return failMode;
  }

  public void setFailMode(FailMode failMode) {
    this.failMode = failMode;
  }

  public int getFailClosedStatus() {
    return failClosedStatus;
  }

  public void setFailClosedStatus(int failClosedStatus) {
    this.failClosedStatus = failClosedStatus;
  }

  public List<String> getTrustedProxies() {
    return trustedProxies;
  }

  public void setTrustedProxies(List<String> trustedProxies) {
    this.trustedProxies = trustedProxies;
  }

  public HeadersConfig getHeaders() {
    return headers;
  }

  public void setHeaders(HeadersConfig headers) {
    this.headers = headers;
  }

  public LocalConfig getLocal() {
    return local;
  }

  public void setLocal(LocalConfig local) {
    this.local = local;
  }

  public RedisConfig getRedis() {
    return redis;
  }

  public void setRedis(RedisConfig redis) {
    this.redis = redis;
  }

  public AdminConfig getAdmin() {
    return admin;
  }

  public void setAdmin(AdminConfig admin) {
    this.admin = admin;
  }

  public Map<String, PolicyConfig> getPolicies() {
    return policies;
  }

  public void setPolicies(Map<String, PolicyConfig> policies) {
    this.policies = policies;
  }

  public List<PathRuleConfig> getRules() {
    return rules;
  }

  public void setRules(List<PathRuleConfig> rules) {
    this.rules = rules;
  }

  public ProblemConfig getProblem() {
    return problem;
  }

  public void setProblem(ProblemConfig problem) {
    this.problem = problem;
  }

  public AdaptiveGlobalConfig getAdaptive() {
    return adaptive;
  }

  public void setAdaptive(AdaptiveGlobalConfig adaptive) {
    this.adaptive = adaptive;
  }

  public static class AdaptiveGlobalConfig {
    private boolean enabled = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }
  }

  public static class HeadersConfig {
    private boolean enabled = true;
    private String style = "LEGACY"; // LEGACY | IETF | BOTH

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public String getStyle() {
      return style;
    }

    public void setStyle(String style) {
      this.style = style;
    }
  }

  public static class LocalConfig {
    private long maxKeys = 100_000;
    private java.time.Duration idleTtl = java.time.Duration.ofMinutes(10);

    public long getMaxKeys() {
      return maxKeys;
    }

    public void setMaxKeys(long maxKeys) {
      this.maxKeys = maxKeys;
    }

    public java.time.Duration getIdleTtl() {
      return idleTtl;
    }

    public void setIdleTtl(java.time.Duration idleTtl) {
      this.idleTtl = idleTtl;
    }
  }

  public static class CircuitBreakerConfig {
    private int failureThreshold = 5;
    private java.time.Duration openDuration = java.time.Duration.ofSeconds(5);

    public int getFailureThreshold() {
      return failureThreshold;
    }

    public void setFailureThreshold(int failureThreshold) {
      this.failureThreshold = failureThreshold;
    }

    public java.time.Duration getOpenDuration() {
      return openDuration;
    }

    public void setOpenDuration(java.time.Duration openDuration) {
      this.openDuration = openDuration;
    }
  }

  public static class RedisConfig {
    private boolean cluster;
    private java.time.Duration topologyRefreshPeriod = java.time.Duration.ofSeconds(30);

    /** Periodic Redis Cluster discovery when an unreachable primary cannot send redirects. */
    public java.time.Duration getTopologyRefreshPeriod() {
      return topologyRefreshPeriod;
    }

    public void setTopologyRefreshPeriod(java.time.Duration period) {
      if (period == null || period.compareTo(java.time.Duration.ofSeconds(1)) < 0) {
        var result = new io.github.ezmanish.trafficcontrol.spring.validation.ValidationResult();
        result.addError(
            "V-022",
            "trafficcontrol.redis.topology-refresh-period",
            "Refresh period must be at least 1s");
        var error =
            new io.github.ezmanish.trafficcontrol.spring.validation.InvalidConfigurationException(
                result);
        // Preserve the setter's exception contract and expose structured diagnostics to Boot.
        throw new IllegalArgumentException(error.getMessage(), error);
      }
      this.topologyRefreshPeriod = period;
    }

    private CircuitBreakerConfig circuitBreaker = new CircuitBreakerConfig();

    public boolean isCluster() {
      return cluster;
    }

    public void setCluster(boolean cluster) {
      this.cluster = cluster;
    }

    public CircuitBreakerConfig getCircuitBreaker() {
      return circuitBreaker;
    }

    public void setCircuitBreaker(CircuitBreakerConfig circuitBreaker) {
      this.circuitBreaker = circuitBreaker;
    }

    private String namespace;

    public String getNamespace() {
      return namespace;
    }

    public void setNamespace(String namespace) {
      this.namespace = namespace;
    }

    public String requireNamespace() {
      if (namespace == null || !namespace.matches("[a-zA-Z0-9_.-]{1,80}")) {
        var res = new io.github.ezmanish.trafficcontrol.spring.validation.ValidationResult();
        res.addError(
            "V-022",
            "trafficcontrol.redis.namespace",
            "trafficcontrol.redis.namespace must identify the deployment using 1-80 letters, digits, dots, dashes or underscores");
        throw new io.github.ezmanish.trafficcontrol.spring.validation.InvalidConfigurationException(
            res);
      }
      return namespace;
    }

    private String url;
    private java.time.Duration commandTimeout = java.time.Duration.ofSeconds(2);
    private java.time.Duration connectTimeout = java.time.Duration.ofSeconds(2);
    private String username;
    private String password;
    private boolean ssl = false;

    public String getUrl() {
      return url;
    }

    public void setUrl(String url) {
      this.url = url;
    }

    public java.time.Duration getCommandTimeout() {
      return commandTimeout;
    }

    public void setCommandTimeout(java.time.Duration commandTimeout) {
      this.commandTimeout = commandTimeout;
    }

    public java.time.Duration getConnectTimeout() {
      return connectTimeout;
    }

    public void setConnectTimeout(java.time.Duration connectTimeout) {
      this.connectTimeout = connectTimeout;
    }

    public String getUsername() {
      return username;
    }

    public void setUsername(String username) {
      this.username = username;
    }

    public String getPassword() {
      return password;
    }

    public void setPassword(String password) {
      this.password = password;
    }

    public boolean isSsl() {
      return ssl;
    }

    public void setSsl(boolean ssl) {
      this.ssl = ssl;
    }
  }

  public static class AdminConfig {
    private boolean enabled = false;
    private String basePath = "/trafficcontrol/admin";
    private String role = "TRAFFICCONTROL_ADMIN";
    private java.time.Duration pollInterval = java.time.Duration.ofSeconds(30);

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public String getBasePath() {
      return basePath;
    }

    public void setBasePath(String basePath) {
      this.basePath = basePath;
    }

    public String getRole() {
      return role;
    }

    public void setRole(String role) {
      this.role = role;
    }

    public java.time.Duration getPollInterval() {
      return pollInterval;
    }

    public void setPollInterval(java.time.Duration pollInterval) {
      this.pollInterval = pollInterval;
    }
  }

  public static class PolicyConfig {
    private RateLimitKey key = RateLimitKey.USER;
    private List<RateLimitKey> components = new ArrayList<>();
    private String apiKeyHeader = "X-API-Key";
    private String claim = "sub";
    private TenantConfig tenant = new TenantConfig();
    private String keyResolver;
    private String planResolver;
    private Algorithm algorithm = Algorithm.TOKEN_BUCKET;
    private FailMode failMode;
    private OnMissingKeyStrategy onMissingKey = OnMissingKeyStrategy.FALLBACK_IP;
    private List<RuleConfig> rules = new ArrayList<>();
    private ConcurrencyConfig concurrency;
    private Map<String, PlanConfig> plans = new LinkedHashMap<>();
    private AdaptiveConfigProperties adaptive = new AdaptiveConfigProperties();

    public RateLimitKey getKey() {
      return key;
    }

    public void setKey(RateLimitKey key) {
      this.key = key;
    }

    public List<RateLimitKey> getComponents() {
      return components;
    }

    public void setComponents(List<RateLimitKey> components) {
      this.components = components;
    }

    public String getApiKeyHeader() {
      return apiKeyHeader;
    }

    public void setApiKeyHeader(String apiKeyHeader) {
      this.apiKeyHeader = apiKeyHeader;
    }

    public String getClaim() {
      return claim;
    }

    public void setClaim(String claim) {
      this.claim = claim;
    }

    public TenantConfig getTenant() {
      return tenant;
    }

    public void setTenant(TenantConfig tenant) {
      this.tenant = tenant;
    }

    public String getKeyResolver() {
      return keyResolver;
    }

    public void setKeyResolver(String keyResolver) {
      this.keyResolver = keyResolver;
    }

    public String getPlanResolver() {
      return planResolver;
    }

    public void setPlanResolver(String planResolver) {
      this.planResolver = planResolver;
    }

    public Algorithm getAlgorithm() {
      return algorithm;
    }

    public void setAlgorithm(Algorithm algorithm) {
      this.algorithm = algorithm;
    }

    public FailMode getFailMode() {
      return failMode;
    }

    public void setFailMode(FailMode failMode) {
      this.failMode = failMode;
    }

    public OnMissingKeyStrategy getOnMissingKey() {
      return onMissingKey;
    }

    public void setOnMissingKey(OnMissingKeyStrategy onMissingKey) {
      this.onMissingKey = onMissingKey;
    }

    public List<RuleConfig> getRules() {
      return rules;
    }

    public void setRules(List<RuleConfig> rules) {
      this.rules = rules;
    }

    public ConcurrencyConfig getConcurrency() {
      return concurrency;
    }

    public void setConcurrency(ConcurrencyConfig concurrency) {
      this.concurrency = concurrency;
    }

    public Map<String, PlanConfig> getPlans() {
      return plans;
    }

    public void setPlans(Map<String, PlanConfig> plans) {
      this.plans = plans;
    }

    public AdaptiveConfigProperties getAdaptive() {
      return adaptive;
    }

    public void setAdaptive(AdaptiveConfigProperties adaptive) {
      this.adaptive = adaptive;
    }
  }

  public static class TenantConfig {
    private String source = "CLAIM"; // CLAIM | HEADER
    private String name = "tenant_id";

    public String getSource() {
      return source;
    }

    public void setSource(String source) {
      this.source = source;
    }

    public String getName() {
      return name;
    }

    public void setName(String name) {
      this.name = name;
    }
  }

  public static class RuleConfig {
    private String id;
    private Algorithm algorithm;
    private long requests;
    private String window;
    private long burst;

    public String getId() {
      return id;
    }

    public void setId(String id) {
      this.id = id;
    }

    public Algorithm getAlgorithm() {
      return algorithm;
    }

    public void setAlgorithm(Algorithm algorithm) {
      this.algorithm = algorithm;
    }

    public long getRequests() {
      return requests;
    }

    public void setRequests(long requests) {
      this.requests = requests;
    }

    public String getWindow() {
      return window;
    }

    public void setWindow(String window) {
      this.window = window;
    }

    public long getBurst() {
      return burst;
    }

    public void setBurst(long burst) {
      this.burst = burst;
    }
  }

  public static class ConcurrencyConfig {
    private int max;
    private String wait = "0ms";
    private String leaseTtl = "30s";

    public int getMax() {
      return max;
    }

    public void setMax(int max) {
      this.max = max;
    }

    public String getWait() {
      return wait;
    }

    public void setWait(String wait) {
      this.wait = wait;
    }

    public String getLeaseTtl() {
      return leaseTtl;
    }

    public void setLeaseTtl(String leaseTtl) {
      this.leaseTtl = leaseTtl;
    }
  }

  public static class PlanConfig {
    private long requests;
    private String window;
    private long burst;
    private Algorithm algorithm;

    public long getRequests() {
      return requests;
    }

    public void setRequests(long requests) {
      this.requests = requests;
    }

    public String getWindow() {
      return window;
    }

    public void setWindow(String window) {
      this.window = window;
    }

    public long getBurst() {
      return burst;
    }

    public void setBurst(long burst) {
      this.burst = burst;
    }

    public Algorithm getAlgorithm() {
      return algorithm;
    }

    public void setAlgorithm(Algorithm algorithm) {
      this.algorithm = algorithm;
    }
  }

  public static class AdaptiveConfigProperties {
    private boolean enabled = false;
    private double minMultiplier = 0.25;
    private String targetP95 = "200ms";
    private boolean freeze = false;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public double getMinMultiplier() {
      return minMultiplier;
    }

    public void setMinMultiplier(double minMultiplier) {
      this.minMultiplier = minMultiplier;
    }

    public String getTargetP95() {
      return targetP95;
    }

    public void setTargetP95(String targetP95) {
      this.targetP95 = targetP95;
    }

    public boolean isFreeze() {
      return freeze;
    }

    public void setFreeze(boolean freeze) {
      this.freeze = freeze;
    }
  }

  public static class PathRuleConfig {
    private String path;
    private String method;
    private String policy;

    public String getPath() {
      return path;
    }

    public void setPath(String path) {
      this.path = path;
    }

    public String getMethod() {
      return method;
    }

    public void setMethod(String method) {
      this.method = method;
    }

    public String getPolicy() {
      return policy;
    }

    public void setPolicy(String policy) {
      this.policy = policy;
    }
  }

  public static class ProblemConfig {
    private String baseUri = "urn:trafficcontrol:problem:";
    private boolean exposeDetails = false;
    private boolean includeInstance = false;

    public String getBaseUri() {
      return baseUri;
    }

    public void setBaseUri(String baseUri) {
      this.baseUri = baseUri;
    }

    public boolean isExposeDetails() {
      return exposeDetails;
    }

    public void setExposeDetails(boolean exposeDetails) {
      this.exposeDetails = exposeDetails;
    }

    public boolean isIncludeInstance() {
      return includeInstance;
    }

    public void setIncludeInstance(boolean includeInstance) {
      this.includeInstance = includeInstance;
    }
  }
}
