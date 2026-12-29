package io.github.ezmanish.trafficcontrol.spring.validation;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitKey;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimitPolicy;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.ConcurrencyConfig;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.PathRuleConfig;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.PolicyConfig;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.RuleConfig;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.env.MockEnvironment;

class PolicyConfigValidatorTest {

  private PolicyConfigValidator validator;
  private TrafficControlProperties properties;

  @BeforeEach
  void setUp() {
    validator = new PolicyConfigValidator();
    properties = new TrafficControlProperties();
  }

  @Test
  @DisplayName("V-001: Policy name must match regex ^[a-z][a-z0-9-]{1,62}$")
  void testV001_InvalidPolicyName() {
    PolicyConfig policy = new PolicyConfig();
    policy.getRules().add(createRule("r1", 10, "1m"));
    properties.getPolicies().put("Invalid_Name!", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-001"));
  }

  @Test
  @DisplayName("V-002: Policy must have at least one rate rule or concurrency block")
  void testV002_EmptyPolicy() {
    PolicyConfig policy = new PolicyConfig();
    properties.getPolicies().put("login", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-002"));
  }

  @Test
  @DisplayName("V-003: Duplicate rule IDs are rejected")
  void testV003_DuplicateRuleIds() {
    PolicyConfig policy = new PolicyConfig();
    policy.getRules().add(createRule("r1", 10, "1m"));
    policy.getRules().add(createRule("r1", 100, "1h"));
    properties.getPolicies().put("login", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-003"));
  }

  @Test
  @DisplayName("V-004: Requests out of range (0 or > 1 billion) rejected")
  void testV004_RequestsOutOfRange() {
    PolicyConfig policy = new PolicyConfig();
    policy.getRules().add(createRule("r1", 0, "1m"));
    properties.getPolicies().put("login", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-004"));
  }

  @Test
  @DisplayName("V-005 & V-006: Invalid window format and out of range window rejected")
  void testV005_V006_InvalidWindow() {
    PolicyConfig policy1 = new PolicyConfig();
    policy1.getRules().add(createRule("r1", 10, "1x"));
    properties.getPolicies().put("login", policy1);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-005"));

    properties.getPolicies().clear();
    PolicyConfig policy2 = new PolicyConfig();
    policy2.getRules().add(createRule("r1", 10, "10d")); // > 7 days
    properties.getPolicies().put("login", policy2);

    ValidationResult result2 = validator.validate(properties);
    assertThat(result2.hasErrors()).isTrue();
    assertThat(result2.getErrors()).anyMatch(e -> e.code().equals("V-006"));
  }

  @Test
  @DisplayName("V-007: Burst on non-token-bucket algorithm is rejected")
  void testV007_BurstOnFixedWindow() {
    PolicyConfig policy = new PolicyConfig();
    RuleConfig rule = createRule("r1", 10, "1m");
    rule.setAlgorithm(Algorithm.FIXED_WINDOW);
    rule.setBurst(20);
    policy.getRules().add(rule);
    properties.getPolicies().put("login", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-007"));
  }

  @Test
  @DisplayName("V-010 & V-011: Concurrency limits validation")
  void testV010_V011_ConcurrencyValidation() {
    PolicyConfig policy = new PolicyConfig();
    ConcurrencyConfig cc = new ConcurrencyConfig();
    cc.setMax(0); // invalid
    cc.setLeaseTtl("5d"); // invalid (> 1h)
    policy.setConcurrency(cc);
    properties.getPolicies().put("login", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-010"));
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-011"));
  }

  @Test
  @DisplayName("V-014: CUSTOM key without keyResolver bean is rejected")
  void testV014_CustomKeyWithoutResolver() {
    PolicyConfig policy = new PolicyConfig();
    policy.setKey(RateLimitKey.CUSTOM);
    policy.getRules().add(createRule("r1", 10, "1m"));
    properties.getPolicies().put("login", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-014"));
  }

  @Test
  @DisplayName("V-018: Path rules referencing unknown policy")
  void testV018_UnknownPolicyInPathRule() {
    PathRuleConfig pr = new PathRuleConfig();
    pr.setPath("/api/login");
    pr.setPolicy("unknown-policy");
    properties.getRules().add(pr);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-018"));
  }

  @Test
  @DisplayName("V-020: @RateLimitPolicy referencing unknown policy with 'did you mean' hint")
  void testV020_UnknownPolicyAnnotation() throws Exception {
    PolicyConfig policy = new PolicyConfig();
    policy.getRules().add(createRule("r1", 10, "1m"));
    properties.getPolicies().put("login", policy);

    ValidationResult result = new ValidationResult();
    Method method = SampleController.class.getMethod("misspelledPolicy");
    validator.validateMethod(method, SampleController.class, properties.getPolicies(), result);

    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors())
        .anyMatch(e -> e.code().equals("V-020") && e.message().contains("did you mean 'login'?"));
  }

  @Test
  @DisplayName("V-021: Both @RateLimit and @RateLimitPolicy on the same method is rejected")
  void testV021_ConflictingAnnotations() throws Exception {
    ValidationResult result = new ValidationResult();
    Method method = SampleController.class.getMethod("conflictingAnnotations");
    validator.validateMethod(method, SampleController.class, properties.getPolicies(), result);

    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-021"));
  }

  @Test
  @DisplayName("V-025: Invalid trusted-proxies CIDR notation")
  void testV025_InvalidCidr() {
    properties.setTrustedProxies(List.of("192.168.1.500/24"));
    ValidationResult result = validator.validate(properties);

    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-025"));
  }

  @Test
  @DisplayName("V-028: Warning when two identical rules exist in policy")
  void testV028_IdenticalRulesWarning() {
    PolicyConfig policy = new PolicyConfig();
    policy.getRules().add(createRule("r1", 10, "1m"));
    policy.getRules().add(createRule("r2", 10, "1m"));
    properties.getPolicies().put("login", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isFalse();
    assertThat(result.getWarnings()).anyMatch(w -> w.code().equals("V-028"));
  }

  @Test
  @DisplayName("V-029: COMPOSITE requires 2 to 3 distinct valid components")
  void testV029_CompositeValidation() {
    PolicyConfig policy = new PolicyConfig();
    policy.setKey(RateLimitKey.COMPOSITE);
    policy.setComponents(List.of(RateLimitKey.USER)); // Only 1 component!
    policy.getRules().add(createRule("r1", 10, "1m"));
    properties.getPolicies().put("login", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-029"));
  }

  @Test
  @DisplayName("TC-155: V-027 admin enabled without security fails validation")
  void testV027_AdminEnabledWithoutSecurity() {
    properties.getAdmin().setEnabled(true);
    ValidationResult result = validator.validate(properties, false);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-027"));

    ValidationResult resultWithSec = validator.validate(properties, true);
    assertThat(resultWithSec.hasErrors()).isFalse();
  }

  @Test
  @DisplayName("V-006 & V-002: Sub-second ms windows and plan-only policies are valid")
  void testMillisecondWindowsAndPlanOnlyPoliciesAllowed() {
    PolicyConfig msPolicy = new PolicyConfig();
    msPolicy.getRules().add(createRule("r1", 5, "500ms"));
    properties.getPolicies().put("subsec", msPolicy);

    PolicyConfig planOnly = new PolicyConfig();
    var free = new TrafficControlProperties.PlanConfig();
    free.setRequests(10);
    free.setWindow("1m");
    planOnly.getPlans().put("free", free);
    properties.getPolicies().put("tiered", planOnly);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isFalse();
  }

  @Test
  @DisplayName("V-022: Invalid store or store=redis without namespace is rejected")
  void testStoreAndRedisNamespaceValidation() {
    properties.setStore("inmemory");
    ValidationResult invalidStore = validator.validate(properties);
    assertThat(invalidStore.getErrors()).anyMatch(e -> e.code().equals("V-022"));

    properties.setStore("redis");
    properties.getRedis().setUrl("redis://localhost:6379");
    properties.getRedis().setNamespace(null);
    ValidationResult missingNs = validator.validate(properties);
    assertThat(missingNs.getErrors())
        .anyMatch(e -> e.code().equals("V-022") && e.path().contains("namespace"));
  }

  @Test
  @DisplayName("@RateLimit annotations are validated at startup")
  void testRateLimitAnnotationValidation() throws Exception {
    ValidationResult badResult = new ValidationResult();
    Method bad = SampleController.class.getMethod("invalidRateLimit");
    validator.validateMethod(bad, SampleController.class, properties.getPolicies(), badResult);
    assertThat(badResult.hasErrors()).isTrue();
    assertThat(badResult.getErrors()).anyMatch(e -> e.code().equals("V-004"));
    assertThat(badResult.getErrors()).anyMatch(e -> e.code().equals("V-005"));

    ValidationResult goodResult = new ValidationResult();
    Method good = SampleController.class.getMethod("validKeyExpression");
    validator.validateMethod(good, SampleController.class, properties.getPolicies(), goodResult);
    assertThat(goodResult.hasErrors()).isFalse();
  }

  @Test
  @DisplayName("V-016: Unknown on-missing-key strategy fails validation")
  void testV016_UnknownOnMissingKey() {
    PolicyConfig policy = new PolicyConfig();
    policy.getRules().add(createRule("r1", 10, "1m"));
    policy.setOnMissingKey(null);
    properties.getPolicies().put("login", policy);

    ValidationResult result = validator.validate(properties);
    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).anyMatch(e -> e.code().equals("V-016"));
  }

  @Test
  @DisplayName("V-024: Unknown YAML keys fail validation in strict mode and warn when strict=false")
  void testV024_UnknownKeysStrictAndPermissive() {
    MockEnvironment env = new MockEnvironment();
    env.setProperty("trafficcontrol.policies.login.on-failure", "FAIL_CLOSED");
    env.setProperty("trafficcontrol.stor", "local");

    ValidationResult strictResult = validator.validate(properties, false, env);
    assertThat(strictResult.hasErrors()).isTrue();
    assertThat(strictResult.getErrors())
        .anyMatch(e -> e.code().equals("V-024") && e.message().contains("fail-mode"));
    assertThat(strictResult.getErrors())
        .anyMatch(e -> e.code().equals("V-024") && e.message().contains("store"));

    properties.setStrict(false);
    ValidationResult lenientResult = validator.validate(properties, false, env);
    assertThat(lenientResult.hasErrors()).isFalse();
    assertThat(lenientResult.getWarnings()).hasSize(2).allMatch(w -> w.code().equals("V-024"));

    // Maven/Gradle -Dtrafficcontrol.version system property must not trigger V-024
    MockEnvironment sysPropEnv = new MockEnvironment();
    sysPropEnv
        .getPropertySources()
        .addLast(
            new MapPropertySource(
                StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
                Map.of("trafficcontrol.version", "1.0.0")));
    assertThat(validator.validate(properties, false, sysPropEnv).hasErrors()).isFalse();
  }

  @Test
  @DisplayName("V-024: Supported schema-version=1 passes and unsupported schema-version fails")
  void testV024_SchemaVersionValidation() {
    MockEnvironment env = new MockEnvironment();
    env.setProperty("trafficcontrol.schema-version", "1");
    env.setProperty("trafficcontrol.policies.login.key", "IP");
    env.setProperty("trafficcontrol.policies.login.fail-mode", "FAIL_CLOSED");
    env.setProperty("trafficcontrol.policies.login.rules[0].requests", "5");
    env.setProperty("trafficcontrol.policies.login.rules[0].window", "1m");

    PolicyConfig login = new PolicyConfig();
    login.getRules().add(createRule("r1", 5, "1m"));
    properties.setPolicies(Map.of("login", login));

    assertThat(validator.validate(properties, false, env).hasErrors()).isFalse();

    properties.setSchemaVersion(2);
    ValidationResult badSchema = validator.validate(properties, false, env);
    assertThat(badSchema.hasErrors()).isTrue();
    assertThat(badSchema.getErrors()).anyMatch(e -> e.code().equals("V-024"));
  }

  @Test
  @DisplayName("V-011/V-012/V-013/V-017/V-019/V-022/V-028 and adaptive kill-switch schema keys")
  void testRemainingValidationRulesAndBoundaryPrecision() {
    // V-011 & V-013 boundary ms precision + V-012 timeout warning
    MockEnvironment env = new MockEnvironment();
    env.setProperty("spring.mvc.async.request-timeout", "30s");
    PolicyConfig concWarn = new PolicyConfig();
    ConcurrencyConfig cw = new ConcurrencyConfig();
    cw.setMax(5);
    cw.setLeaseTtl("10s");
    cw.setWait("500ms");
    concWarn.setConcurrency(cw);
    properties.setPolicies(Map.of("conc", concWarn));
    ValidationResult warnRes = validator.validate(properties, false, env);
    assertThat(warnRes.hasErrors()).isFalse();
    assertThat(warnRes.getWarnings()).anyMatch(w -> w.code().equals("V-012"));

    cw.setLeaseTtl("3601s");
    cw.setWait("30001ms");
    ValidationResult boundErr = validator.validate(properties, false, env);
    assertThat(boundErr.getErrors()).anyMatch(e -> e.code().equals("V-011"));
    assertThat(boundErr.getErrors()).anyMatch(e -> e.code().equals("V-013"));

    // V-017 plan burst on non-bucket algo
    properties = new TrafficControlProperties();
    PolicyConfig planBad = new PolicyConfig();
    var plan = new TrafficControlProperties.PlanConfig();
    plan.setAlgorithm(Algorithm.FIXED_WINDOW);
    plan.setRequests(10);
    plan.setWindow("1m");
    plan.setBurst(20);
    planBad.setPlans(Map.of("pro", plan));
    properties.setPolicies(Map.of("plan-bad", planBad));
    assertThat(validator.validate(properties).getErrors()).anyMatch(e -> e.code().equals("V-017"));

    // V-019 overlapping equal-specificity path rules warning (distinct patterns)
    properties = new TrafficControlProperties();
    PolicyConfig p = new PolicyConfig();
    p.getRules().add(createRule("r1", 5, "1m"));
    properties.setPolicies(Map.of("p1", p));
    PathRuleConfig pr1 = new PathRuleConfig();
    pr1.setPath("/api/*/items");
    pr1.setMethod("GET");
    pr1.setPolicy("p1");
    PathRuleConfig pr2 = new PathRuleConfig();
    pr2.setPath("/api/v1/*");
    pr2.setMethod("GET");
    pr2.setPolicy("p1");
    properties.setRules(List.of(pr1, pr2));
    ValidationResult v019 = validator.validate(properties);
    assertThat(v019.hasErrors()).isFalse();
    assertThat(v019.getWarnings()).anyMatch(w -> w.code().equals("V-019"));

    // V-028 normalized duplicate rules (1m vs 60s and implicit default algorithm)
    properties = new TrafficControlProperties();
    PolicyConfig dupNorm = new PolicyConfig();
    dupNorm.getRules().add(createRule("r1", 10, "1m"));
    RuleConfig explicitTb = createRule("r2", 10, "60s");
    explicitTb.setAlgorithm(Algorithm.TOKEN_BUCKET);
    dupNorm.getRules().add(explicitTb);
    properties.setPolicies(Map.of("dup-norm", dupNorm));
    assertThat(validator.validate(properties).getWarnings())
        .anyMatch(w -> w.code().equals("V-028"));

    // V-022 malformed cluster seed URL
    properties = new TrafficControlProperties();
    properties.setStore("redis");
    properties.getRedis().setCluster(true);
    properties.getRedis().setUrl("redis://localhost:7000, ");
    properties.getRedis().setNamespace("ns");
    assertThat(validator.validate(properties).getErrors()).anyMatch(e -> e.code().equals("V-022"));

    // Global adaptive.enabled and adaptive.freeze allowed under strict V-024
    MockEnvironment adaptEnv = new MockEnvironment();
    adaptEnv.setProperty("trafficcontrol.adaptive.enabled", "false");
    adaptEnv.setProperty("trafficcontrol.policies.ap.key", "IP");
    adaptEnv.setProperty("trafficcontrol.policies.ap.adaptive.enabled", "true");
    adaptEnv.setProperty("trafficcontrol.policies.ap.adaptive.freeze", "true");
    adaptEnv.setProperty("trafficcontrol.policies.ap.adaptive.target-p95", "100ms");
    adaptEnv.setProperty("trafficcontrol.policies.ap.rules[0].requests", "10");
    adaptEnv.setProperty("trafficcontrol.policies.ap.rules[0].window", "1m");
    properties = new TrafficControlProperties();
    PolicyConfig ap = new PolicyConfig();
    ap.getAdaptive().setEnabled(true);
    ap.getAdaptive().setFreeze(true);
    ap.getRules().add(createRule("r1", 10, "1m"));
    properties.setPolicies(Map.of("ap", ap));
    assertThat(validator.validate(properties, false, adaptEnv).hasErrors()).isFalse();
  }

  private RuleConfig createRule(String id, long requests, String window) {
    RuleConfig r = new RuleConfig();
    r.setId(id);
    r.setRequests(requests);
    r.setWindow(window);
    return r;
  }

  static class SampleController {
    @RateLimitPolicy("logn")
    public void misspelledPolicy() {}

    @RateLimit(requests = 10, window = "1m")
    @RateLimitPolicy("login")
    public void conflictingAnnotations() {}

    @RateLimit(requests = 0, window = "invalid")
    public void invalidRateLimit() {}

    @RateLimit(
        requests = 5,
        window = "1m",
        key = RateLimitKey.CUSTOM,
        keyExpression = "#headers['x-user']")
    public void validKeyExpression() {}
  }

  @Test
  void rejectsUnsafeGcraAndNan() {
    PolicyConfig policy = new PolicyConfig();
    var rule = createRule("r1", 7, "604799999ms");
    rule.setAlgorithm(Algorithm.GCRA);
    rule.setBurst(1000003);
    policy.getRules().add(rule);
    policy.getAdaptive().setEnabled(true);
    policy.getAdaptive().setMinMultiplier(Double.NaN);
    properties.getPolicies().put("api", policy);
    assertThat(validator.validate(properties).getErrors())
        .extracting(e -> e.code())
        .contains("V-008", "V-023");
  }

  @Test
  void nullPathRulesHaveIndexedDiagnostics() {
    properties.setRules(java.util.Arrays.asList(null, new PathRuleConfig(), null));
    io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry.forStartup(properties);
    assertThat(validator.validate(properties).formatReport())
        .contains("[V-018] rules[0]:", "[V-018] rules[2]:");
  }

  @Test
  void warnsBeforeApplyingPollFloor() {
    properties.getAdmin().setPollInterval(java.time.Duration.ofMillis(200));
    assertThat(validator.validate(properties).getWarnings())
        .anyMatch(w -> w.path().equals("trafficcontrol.admin.poll-interval"));
    properties.getAdmin().setPollInterval(java.time.Duration.ofSeconds(1));
    assertThat(validator.validate(properties).getWarnings()).isEmpty();
  }
}
