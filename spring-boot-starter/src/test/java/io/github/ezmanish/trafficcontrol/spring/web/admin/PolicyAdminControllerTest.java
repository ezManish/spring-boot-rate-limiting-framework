package io.github.ezmanish.trafficcontrol.spring.web.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.PathRuleConfig;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.PolicyConfig;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.RuleConfig;
import io.github.ezmanish.trafficcontrol.spring.validation.PolicyConfigValidator;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class PolicyAdminControllerTest {

  private PolicyRegistry registry;
  private PolicyConfigValidator validator;
  private PolicyAuditLog auditLog;
  private PolicyAdminController controller;
  private ObjectMapper objectMapper;
  private Principal principal;

  @Test
  void invalidRollbackIsBadRequest() {
    assertThat(controller.rollback(Map.of("toVersion", "unknown"), "1", principal).getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void identicalPutReturns200WithVersionUnchanged() {
    var initial = registry.getSnapshot();
    ResponseEntity<?> response =
        controller.putPolicy("api", initial.rawConfigs().get("api"), "1", principal);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"1\"");
    assertThat(registry.getSnapshot().version()).isEqualTo(1L);
    assertThat(auditLog.getEntries(10)).isEmpty();
  }

  @Test
  void sameEtagCommitsOneRevisionAndOneAuditEntry() throws Exception {
    var updated = new PolicyConfig();
    var rule = new RuleConfig();
    rule.setRequests(100);
    rule.setWindow("1m");
    updated.setRules(List.of(rule));
    var start = new java.util.concurrent.CountDownLatch(1);
    try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      java.util.concurrent.Callable<Integer> update =
          () -> {
            start.await();
            return controller.putPolicy("api", updated, "1", principal).getStatusCode().value();
          };
      var left = workers.submit(update);
      var right = workers.submit(update);
      start.countDown();
      assertThat(
              List.of(
                  left.get(5, java.util.concurrent.TimeUnit.SECONDS),
                  right.get(5, java.util.concurrent.TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 412);
      assertThat(auditLog.getEntries(10)).hasSize(1);
    }
  }

  @BeforeEach
  void setUp() {
    objectMapper = new ObjectMapper();
    validator = new PolicyConfigValidator();
    auditLog = new PolicyAuditLog();
    principal = () -> "superadmin";

    TrafficControlProperties props = new TrafficControlProperties();
    PolicyConfig policy = new PolicyConfig();
    RuleConfig rule = new RuleConfig();
    rule.setRequests(50);
    rule.setWindow("1m");
    policy.setRules(List.of(rule));
    props.setPolicies(Map.of("api", policy));

    PathRuleConfig pr = new PathRuleConfig();
    pr.setPath("/api/**");
    pr.setPolicy("api");
    props.setRules(List.of(pr));

    registry = new PolicyRegistry(props);
    controller =
        new PolicyAdminController(registry, validator, auditLog, Optional.empty(), objectMapper);
  }

  @Test
  @DisplayName("GET /policies returns active snapshot and ETag header matching version")
  void testGetPoliciesReturnsSnapshotAndETag() {
    ResponseEntity<Map<String, Object>> response = controller.getPolicies();

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"1\"");
    assertThat(response.getBody()).containsKeys("version", "checksum", "policies");
    assertThat(response.getBody().get("version")).isEqualTo(1L);
  }

  @Test
  @DisplayName("GET /policies/{name} returns 200 for existing and 404 for missing policy")
  void testGetPolicyByName() {
    ResponseEntity<?> ok = controller.getPolicy("api");
    assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(ok.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"1\"");

    ResponseEntity<?> notFound = controller.getPolicy("missing");
    assertThat(notFound.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  @DisplayName("PUT /policies/{name} rejects request with 428 when If-Match header is missing")
  void testPutRequiresIfMatchHeader() {
    PolicyConfig newPolicy = new PolicyConfig();
    ResponseEntity<?> response = controller.putPolicy("new-policy", newPolicy, null, principal);

    assertThat(response.getStatusCode().value()).isEqualTo(428);
  }

  @Test
  @DisplayName("PUT /policies/{name} rejects request with 412 when If-Match version mismatches")
  void testPutVersionMismatchReturns412() {
    PolicyConfig newPolicy = new PolicyConfig();
    ResponseEntity<?> response = controller.putPolicy("new-policy", newPolicy, "\"99\"", principal);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
  }

  @Test
  @DisplayName(
      "PUT /policies/{name} returns 422 Problem Details when configuration fails validation")
  void testPutInvalidPolicyReturns422() {
    PolicyConfig invalid = new PolicyConfig();
    RuleConfig r = new RuleConfig();
    r.setRequests(-10); // violates V-004
    r.setWindow("0s"); // violates V-006
    invalid.setRules(List.of(r));

    ResponseEntity<?> response = controller.putPolicy("bad-policy", invalid, "\"1\"", principal);

    assertThat(response.getStatusCode().value()).isEqualTo(422);
    Map<?, ?> body = (Map<?, ?>) response.getBody();
    assertThat(body.get("type")).isEqualTo("urn:trafficcontrol:problem:invalid-policy");
    assertThat(body.get("errors")).isNotNull();
  }

  @Test
  @DisplayName("PUT /policies/{name} creates new policy and returns 201 with updated ETag")
  void testPutCreatesNewPolicy() {
    PolicyConfig valid = new PolicyConfig();
    RuleConfig r = new RuleConfig();
    r.setRequests(200);
    r.setWindow("1m");
    valid.setRules(List.of(r));

    ResponseEntity<?> response = controller.putPolicy("checkout", valid, "\"1\"", principal);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(response.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"2\"");
    assertThat(registry.getSnapshot().version()).isEqualTo(2L);
    assertThat(registry.hasPolicy("checkout")).isTrue();

    // Verify audit log recorded creation
    List<PolicyAuditEntry> audits = auditLog.getEntries(10);
    assertThat(audits).isNotEmpty();
    assertThat(audits.get(0).action()).isEqualTo("CREATE");
    assertThat(audits.get(0).policy()).isEqualTo("checkout");
    assertThat(
            objectMapper
                .valueToTree(controller.getAudit(0).getBody())
                .at("/entries/0/after")
                .isObject())
        .isTrue();
  }

  @Test
  @DisplayName(
      "DELETE /policies/{name} returns 409 Conflict if policy is bound to an active path rule")
  void testDeletePolicyInUseReturns409() {
    ResponseEntity<?> response = controller.deletePolicy("api", "\"1\"", principal);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    Map<?, ?> body = (Map<?, ?>) response.getBody();
    assertThat(body.get("type")).isEqualTo("urn:trafficcontrol:problem:policy-in-use");
    assertThat(registry.hasPolicy("api")).isTrue();
  }

  @Test
  @DisplayName("DELETE /policies/{name} deletes unreferenced policy and returns 204")
  void testDeleteUnreferencedPolicyReturns204() {
    // First create an unreferenced policy
    PolicyConfig valid = new PolicyConfig();
    RuleConfig r = new RuleConfig();
    r.setRequests(10);
    r.setWindow("10s");
    valid.setRules(List.of(r));
    controller.putPolicy("temp", valid, "\"1\"", principal);

    // Now delete it with If-Match: "2"
    ResponseEntity<?> response = controller.deletePolicy("temp", "\"2\"", principal);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(registry.hasPolicy("temp")).isFalse();
    assertThat(registry.getSnapshot().version()).isEqualTo(3L);
  }

  @Test
  @DisplayName("POST /rollback restores previously retained snapshot")
  void testRollbackRestoresPreviousVersion() {
    // Current is v1. Add policy to create v2.
    PolicyConfig valid = new PolicyConfig();
    RuleConfig r = new RuleConfig();
    r.setRequests(15);
    r.setWindow("5s");
    valid.setRules(List.of(r));
    controller.putPolicy("v2-policy", valid, "\"1\"", principal);
    assertThat(registry.hasPolicy("v2-policy")).isTrue();

    // Rollback to v1
    ResponseEntity<?> response = controller.rollback(Map.of("toVersion", 1L), "\"2\"", principal);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(registry.getSnapshot().version()).isEqualTo(3L);
    assertThat(registry.hasPolicy("v2-policy")).isFalse();
    assertThat(registry.hasPolicy("api")).isTrue();
  }

  @Test
  @DisplayName("Pre-operation sync aligns stale node version before If-Match validation")
  void testPreOperationSyncBeforeIfMatch() {
    var syncedController =
        new PolicyAdminController(
            registry,
            validator,
            auditLog,
            Optional.empty(),
            null,
            Optional.of(
                () -> {
                  var snap =
                      registry.compileSnapshot(
                          2L, "other-node", registry.getSnapshot().rawConfigs(), List.of());
                  registry.updateSnapshot(snap);
                }));

    PolicyConfig valid = new PolicyConfig();
    RuleConfig r = new RuleConfig();
    r.setRequests(30);
    r.setWindow("1m");
    valid.setRules(List.of(r));

    // Client knows Redis is at v2 (from another instance) and sends If-Match: "2" to this node
    ResponseEntity<?> response =
        syncedController.putPolicy("synced-policy", valid, "\"2\"", principal);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(registry.getSnapshot().version()).isEqualTo(3L);
  }

  @Test
  void rejectsUnknownPolicyFieldsBeforeCommit() throws Exception {
    var mvc =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
            .addPlaceholderValue("trafficcontrol.admin.base-path", "/admin")
            .build();
    for (String field :
        List.of("\"fail_mode\":\"FAIL_CLOSED\"", "\"adaptive\":{\"enabld\":true}")) {
      mvc.perform(
              org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                      "/admin/policies/typo")
                  .contentType("application/json")
                  .header("If-Match", "\"1\"")
                  .content(
                      "{\"rules\":[{\"id\":\"r1\",\"requests\":10,\"window\":\"1m\"}],"
                          + field
                          + "}"))
          .andExpect(
              org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                  .isBadRequest());
    }
    assertThat(registry.getSnapshot().version()).isEqualTo(1);
  }

  @Test
  void nullElementsAreValidationErrorsWithoutCommitting() throws Exception {
    for (String body :
        List.of(
            "{\"rules\":[null]}",
            "{\"plans\":{\"FREE\":null}}",
            "{\"key\":\"COMPOSITE\",\"components\":[\"IP\",null],\"rules\":[{\"requests\":5,\"window\":\"1m\"}]}")) {
      assertThat(
              controller
                  .putPolicyJson("broken", objectMapper.readTree(body), "1", principal)
                  .getStatusCode()
                  .value())
          .isEqualTo(422);
    }
    assertThat(registry.getSnapshot().version()).isEqualTo(1);
  }

  @Test
  void rollbackOnlyAcceptsOnePositiveIntegerField() {
    for (Object value :
        List.of(
            "1",
            1.0,
            true,
            0,
            -1,
            java.math.BigInteger.ONE.shiftLeft(64).add(java.math.BigInteger.ONE))) {
      assertThat(
              controller
                  .rollback(Map.of("toVersion", value), "*", principal)
                  .getStatusCode()
                  .value())
          .as(value.toString())
          .isEqualTo(400);
    }
    assertThat(
            controller
                .rollback(Map.of("toVersion", 1, "extra", 2), "*", principal)
                .getStatusCode()
                .value())
        .isEqualTo(400);
    assertThat(registry.getSnapshot().version()).isOne();
  }

  @Test
  void invalidEntityTagsCannotMutateSnapshots() {
    for (String tag : List.of("\"\"1\"\"", "\"1", "1\"", "\"*\"", "W/\"1\"", "1,2")) {
      assertThat(
              controller
                  .putPolicy(
                      "new-policy", registry.getSnapshot().rawConfigs().get("api"), tag, principal)
                  .getStatusCode()
                  .value())
          .isEqualTo(412);
      assertThat(controller.deletePolicy("api", tag, principal).getStatusCode().value())
          .isEqualTo(412);
      assertThat(
              controller.rollback(Map.of("toVersion", 1), tag, principal).getStatusCode().value())
          .isEqualTo(412);
    }
    assertThat(registry.getSnapshot().version()).isOne();
  }

  @Test
  void malformedPoliciesHaveProblemTypes() {
    for (var json :
        List.of(objectMapper.createObjectNode().put("bogus", 1), objectMapper.nullNode())) {
      var response = controller.putPolicyJson("api", json, "*", principal);
      assertThat(response.getStatusCode().value()).isEqualTo(400);
      assertThat(((Map<?, ?>) response.getBody()).get("type"))
          .isEqualTo("urn:trafficcontrol:problem:invalid-policy");
    }
  }

  @Test
  void adminErrorsUseCustomBaseUri() {
    var custom =
        new PolicyAdminController(
            registry,
            validator,
            auditLog,
            Optional.empty(),
            objectMapper,
            Optional.empty(),
            "urn:custom:");
    assertThat(((Map<?, ?>) custom.getPolicy("unknown").getBody()).get("type"))
        .isEqualTo("urn:custom:policy-not-found");
    assertThat(
            ((Map<?, ?>) custom.putPolicy("bad", new PolicyConfig(), "*", principal).getBody())
                .get("type"))
        .isEqualTo("urn:custom:invalid-policy");
  }

  @Test
  void adaptiveStateSurvivesHistoryEvictionButNotDeletion() {
    var now = new java.util.concurrent.atomic.AtomicLong(10000);
    var engine =
        new io.github.ezmanish.trafficcontrol.core.api.DefaultRateLimitEngine(
            new io.github.ezmanish.trafficcontrol.store.local.LocalRateLimitStore(now::get),
            now::get,
            null,
            List.of(),
            name ->
                new io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignals(1, 1, 1000, 0));
    registry.bindAdaptiveEngine(engine);
    var adaptive = new PolicyConfig();
    var rule = new RuleConfig();
    rule.setRequests(100);
    rule.setWindow("1s");
    adaptive.setRules(List.of(rule));
    adaptive.getAdaptive().setEnabled(true);
    assertThat(controller.putPolicy("busy", adaptive, "*", principal).getStatusCode().value())
        .isEqualTo(201);
    java.util.function.LongSupplier limit =
        () ->
            engine
                .evaluate(
                    io.github.ezmanish.trafficcontrol.core.api.RequestContext.of("client", "busy"),
                    registry.getSnapshot().namedPolicies().get("busy").policy())
                .limit();
    assertThat(limit.getAsLong()).isEqualTo(100);
    now.addAndGet(5000);
    assertThat(limit.getAsLong()).isEqualTo(70);
    for (int i = 0; i < 21; i++) {
      var other = new PolicyConfig();
      var r = new RuleConfig();
      r.setWindow("10s");
      r.setRequests(20 + i);
      other.setRules(List.of(r));
      assertThat(
              controller
                  .putPolicy("other", other, "*", principal)
                  .getStatusCode()
                  .is2xxSuccessful())
          .isTrue();
    }
    assertThat(auditLog.getRetainedSnapshot(2)).isEmpty();
    assertThat(limit.getAsLong()).isEqualTo(70);
    assertThat(controller.deletePolicy("busy", "*", principal).getStatusCode().value())
        .isEqualTo(204);
    assertThat(controller.putPolicy("busy", adaptive, "*", principal).getStatusCode().value())
        .isEqualTo(201);
    assertThat(limit.getAsLong()).isEqualTo(100);
  }
}
