package io.github.ezmanish.trafficcontrol.spring.web.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ezmanish.trafficcontrol.core.api.Algorithm;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitKey;
import io.github.ezmanish.trafficcontrol.spring.annotation.RateLimit;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.PathRuleConfig;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties.PolicyConfig;
import io.github.ezmanish.trafficcontrol.spring.validation.PolicyConfigValidator;
import io.github.ezmanish.trafficcontrol.spring.validation.ValidationResult;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicySnapshot;
import io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyHistory;
import io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyUpdateBroadcaster;
import java.security.Principal;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * REST controller implementing the TrafficControl Admin API (05_API_SPECIFICATION.md §5). Secured
 * under trafficcontrol.admin.base-path, disabled by default.
 */
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
    prefix = "trafficcontrol.admin",
    name = "enabled",
    havingValue = "true")
@RestController
@RequestMapping("${trafficcontrol.admin.base-path:/trafficcontrol/admin}")
@RateLimit(
    requests = 60,
    window = "1m",
    key = RateLimitKey.USER,
    algorithm = Algorithm.SLIDING_WINDOW_LOG)
public class PolicyAdminController {

  private final String problemBaseUri;
  private final PolicyRegistry policyRegistry;
  private final PolicyConfigValidator validator;
  private final PolicyAuditLog auditLog;
  private final Optional<PolicyUpdateBroadcaster> broadcaster;
  private final ObjectMapper objectMapper;
  private final Optional<PolicyHistory> sharedHistory;
  private final Optional<Runnable> preOperationSync;

  public PolicyAdminController(
      PolicyRegistry policyRegistry,
      PolicyConfigValidator validator,
      PolicyAuditLog auditLog,
      Optional<PolicyUpdateBroadcaster> broadcaster,
      ObjectMapper objectMapper) {
    this(policyRegistry, validator, auditLog, broadcaster, objectMapper, Optional.empty());
  }

  public PolicyAdminController(
      PolicyRegistry policyRegistry,
      PolicyConfigValidator validator,
      PolicyAuditLog auditLog,
      Optional<PolicyUpdateBroadcaster> broadcaster,
      ObjectMapper objectMapper,
      Optional<Runnable> preOperationSync) {
    this(policyRegistry, validator, auditLog, broadcaster, objectMapper, preOperationSync, null);
  }

  public PolicyAdminController(
      PolicyRegistry policyRegistry,
      PolicyConfigValidator validator,
      PolicyAuditLog auditLog,
      Optional<PolicyUpdateBroadcaster> broadcaster,
      ObjectMapper objectMapper,
      Optional<Runnable> preOperationSync,
      String problemBaseUri) {
    this.problemBaseUri =
        problemBaseUri != null
            ? problemBaseUri
            : new TrafficControlProperties.ProblemConfig().getBaseUri();
    this.policyRegistry = Objects.requireNonNull(policyRegistry, "policyRegistry cannot be null");
    this.validator = validator != null ? validator : new PolicyConfigValidator();
    this.auditLog = auditLog != null ? auditLog : new PolicyAuditLog();
    this.broadcaster = broadcaster != null ? broadcaster : Optional.empty();
    this.sharedHistory =
        this.broadcaster.filter(PolicyHistory.class::isInstance).map(PolicyHistory.class::cast);
    this.objectMapper =
        (objectMapper != null ? objectMapper.copy() : new ObjectMapper())
            .findAndRegisterModules()
            .registerModule(
                io.github.ezmanish.trafficcontrol.spring.autoconfigure
                    .TrafficControlAutoConfiguration.algorithmJacksonModule());
    this.preOperationSync = preOperationSync != null ? preOperationSync : Optional.empty();

    // Retain initial startup snapshot
    this.auditLog.retainSnapshot(policyRegistry.getSnapshot());
  }

  @GetMapping(value = "/policies", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<Map<String, Object>> getPolicies() {
    preOperationSync.ifPresent(Runnable::run);
    PolicySnapshot snapshot = policyRegistry.getSnapshot();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("version", snapshot.version());
    body.put("checksum", snapshot.checksum());
    body.put("updatedAt", snapshot.updatedAt().toString());
    body.put("updatedBy", snapshot.updatedBy());
    body.put("policies", snapshot.rawConfigs());

    return ResponseEntity.ok()
        .header(HttpHeaders.ETAG, "\"" + snapshot.version() + "\"")
        .body(body);
  }

  @GetMapping(value = "/policies/{name}", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<?> getPolicy(@PathVariable("name") String name) {
    preOperationSync.ifPresent(Runnable::run);
    PolicySnapshot snapshot = policyRegistry.getSnapshot();
    PolicyConfig config = snapshot.rawConfigs().get(name);
    if (config == null) {
      return ResponseEntity.status(HttpStatus.NOT_FOUND)
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(
              createProblem(
                  "policy-not-found",
                  "Policy Not Found",
                  404,
                  "Policy '" + name + "' does not exist"));
    }

    return ResponseEntity.ok()
        .header(HttpHeaders.ETAG, "\"" + snapshot.version() + "\"")
        .body(config);
  }

  @PutMapping(
      value = "/policies/{name}",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_PROBLEM_JSON_VALUE})
  public ResponseEntity<?> putPolicyJson(
      @PathVariable("name") String name,
      @RequestBody com.fasterxml.jackson.databind.JsonNode body,
      @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      Principal principal) {
    PolicyConfig config;
    try {
      config =
          objectMapper
              .readerFor(PolicyConfig.class)
              .with(
                  com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
              .readValue(body);
    } catch (java.io.IOException invalid) {
      config = null;
    }
    if (config == null) {
      return ResponseEntity.badRequest()
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(
              createProblem(
                  "invalid-policy", "Invalid policy", 400, "Unknown or invalid policy field."));
    }
    return putPolicy(name, config, ifMatch, principal);
  }

  public ResponseEntity<?> putPolicy(
      String name, PolicyConfig config, String ifMatch, Principal principal) {

    preOperationSync.ifPresent(Runnable::run);
    PolicySnapshot current = policyRegistry.getSnapshot();
    String actor = principal != null ? principal.getName() : "unknown";

    // 1. Concurrency control: If-Match check
    var precondition = checkVersion(ifMatch, current.version());
    if (precondition != null) return precondition;

    // 2. Validate policy via PolicyConfigValidator
    TrafficControlProperties validationProps = new TrafficControlProperties();
    Map<String, PolicyConfig> candidatePolicies = new LinkedHashMap<>(current.rawConfigs());
    boolean isNew = !candidatePolicies.containsKey(name);
    candidatePolicies.put(name, config);
    validationProps.setPolicies(candidatePolicies);

    ValidationResult validation = validator.validate(validationProps);
    if (validation.hasErrors()) {
      Map<String, Object> problem = new LinkedHashMap<>();
      problem.put("type", problemBaseUri + "invalid-policy");
      problem.put("title", "Invalid policy");
      problem.put("status", 422);
      List<Map<String, String>> errorList = new ArrayList<>();
      for (io.github.ezmanish.trafficcontrol.spring.validation.ValidationError err :
          validation.getErrors()) {
        errorList.add(Map.of("code", err.code(), "path", err.path(), "message", err.message()));
      }
      problem.put("errors", errorList);
      return ResponseEntity.status(422)
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(problem);
    }

    // 3. Compile and atomically swap
    long nextVersion = current.version() + 1;
    PolicySnapshot nextSnapshot =
        policyRegistry.compileSnapshot(nextVersion, actor, candidatePolicies, current.pathRules());

    // 3a. Identical content -> 200 OK with version unchanged (05_API_SPECIFICATION.md §5)
    if (!isNew) {
      var existingCompiled = current.namedPolicies().get(name);
      var candidateCompiled = nextSnapshot.namedPolicies().get(name);
      if (Objects.equals(existingCompiled, candidateCompiled)) {
        Map<String, Object> unchangedMeta = new LinkedHashMap<>();
        unchangedMeta.put("version", current.version());
        unchangedMeta.put("checksum", current.checksum());
        unchangedMeta.put("updatedAt", current.updatedAt().toString());
        unchangedMeta.put("updatedBy", current.updatedBy());
        return ResponseEntity.ok()
            .header(HttpHeaders.ETAG, "\"" + current.version() + "\"")
            .body(unchangedMeta);
      }
    }

    // 4. Retain snapshot & record audit

    String beforeJson = isNew ? null : serializeQuietly(current.rawConfigs().get(name));
    String afterJson = serializeQuietly(config);
    PolicyAuditEntry entry =
        new PolicyAuditEntry(
            UUID.randomUUID().toString(),
            nextVersion,
            Instant.now(),
            actor,
            isNew ? "CREATE" : "UPDATE",
            name,
            beforeJson,
            afterJson);

    // 5. Broadcast to Redis pub/sub if available
    var failure = commit(current, nextSnapshot, entry);
    if (failure != null) return failure;

    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("version", nextVersion);
    metadata.put("checksum", nextSnapshot.checksum());
    metadata.put("updatedAt", nextSnapshot.updatedAt().toString());
    metadata.put("updatedBy", actor);

    HttpStatus status = isNew ? HttpStatus.CREATED : HttpStatus.OK;
    return ResponseEntity.status(status)
        .header(HttpHeaders.ETAG, "\"" + nextVersion + "\"")
        .body(metadata);
  }

  @DeleteMapping(
      value = "/policies/{name}",
      produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_PROBLEM_JSON_VALUE})
  public ResponseEntity<?> deletePolicy(
      @PathVariable("name") String name,
      @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      Principal principal) {

    preOperationSync.ifPresent(Runnable::run);
    PolicySnapshot current = policyRegistry.getSnapshot();
    String actor = principal != null ? principal.getName() : "unknown";

    var precondition = checkVersion(ifMatch, current.version());
    if (precondition != null) return precondition;

    if (!current.rawConfigs().containsKey(name)) {
      return ResponseEntity.status(HttpStatus.NOT_FOUND)
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(
              createProblem(
                  "policy-not-found",
                  "Policy Not Found",
                  404,
                  "Policy '" + name + "' does not exist"));
    }

    // Check if policy is in use by any path rule
    for (PathRuleConfig pr : current.pathRules()) {
      if (name.equals(pr.getPolicy())) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(
                createProblem(
                    "policy-in-use",
                    "Policy In Use",
                    409,
                    "Policy '" + name + "' is referenced by path rule: " + pr.getPath()));
      }
    }

    long nextVersion = current.version() + 1;
    Map<String, PolicyConfig> candidatePolicies = new LinkedHashMap<>(current.rawConfigs());
    PolicyConfig removedConfig = candidatePolicies.remove(name);

    PolicySnapshot nextSnapshot =
        policyRegistry.compileSnapshot(nextVersion, actor, candidatePolicies, current.pathRules());

    PolicyAuditEntry entry =
        new PolicyAuditEntry(
            UUID.randomUUID().toString(),
            nextVersion,
            Instant.now(),
            actor,
            "DELETE",
            name,
            serializeQuietly(removedConfig),
            null);

    var failure = commit(current, nextSnapshot, entry);
    if (failure != null) return failure;

    return ResponseEntity.noContent().build();
  }

  @PostMapping(
      value = "/rollback",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.APPLICATION_PROBLEM_JSON_VALUE})
  public ResponseEntity<?> rollback(
      @RequestBody Map<String, Object> request,
      @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      Principal principal) {

    preOperationSync.ifPresent(Runnable::run);
    PolicySnapshot current = policyRegistry.getSnapshot();
    String actor = principal != null ? principal.getName() : "unknown";

    var precondition = checkVersion(ifMatch, current.version());
    if (precondition != null) return precondition;

    Object value = request.get("toVersion");
    if (request.size() != 1
        || !(value instanceof Integer
            || value instanceof Long
            || value instanceof java.math.BigInteger)
        || (value instanceof java.math.BigInteger big && big.bitLength() > 63)
        || ((Number) value).longValue() < 1) {
      return ResponseEntity.badRequest()
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(
              createProblem(
                  "invalid-version",
                  "Invalid version",
                  400,
                  "Expected only toVersion, a positive integer."));
    }

    long toVersion = ((Number) value).longValue();
    Optional<PolicySnapshot> targetSnapshotOpt =
        sharedHistory
            .map(
                history ->
                    history.retained(toVersion).map(revision -> revision.compile(policyRegistry)))
            .orElseGet(() -> auditLog.getRetainedSnapshot(toVersion));
    if (targetSnapshotOpt.isEmpty()) {
      return ResponseEntity.status(HttpStatus.NOT_FOUND)
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(
              createProblem(
                  "version-not-retained",
                  "Version Not Retained",
                  404,
                  "Version "
                      + toVersion
                      + " is no longer in retention history (last 20 retained)"));
    }

    PolicySnapshot target = targetSnapshotOpt.get();
    long nextVersion = current.version() + 1;
    PolicySnapshot nextSnapshot =
        policyRegistry.compileSnapshot(nextVersion, actor, target.rawConfigs(), target.pathRules());

    PolicyAuditEntry entry =
        new PolicyAuditEntry(
            UUID.randomUUID().toString(),
            nextVersion,
            Instant.now(),
            actor,
            "ROLLBACK",
            "all",
            "version:" + current.version(),
            "restored_from:" + toVersion);

    var failure = commit(current, nextSnapshot, entry);
    if (failure != null) return failure;

    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("version", nextVersion);
    metadata.put("checksum", nextSnapshot.checksum());
    metadata.put("updatedAt", nextSnapshot.updatedAt().toString());
    metadata.put("updatedBy", actor);

    return ResponseEntity.ok().header(HttpHeaders.ETAG, "\"" + nextVersion + "\"").body(metadata);
  }

  @GetMapping(value = "/audit", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<Map<String, Object>> getAudit(
      @RequestParam(value = "limit", defaultValue = "50") int limit) {
    int safeLimit = Math.clamp(limit, 1, 100);
    List<PolicyAuditEntry> entries =
        sharedHistory
            .map(history -> history.audit(safeLimit))
            .orElseGet(() -> auditLog.getEntries(safeLimit));
    return ResponseEntity.ok(Map.of("entries", entries.stream().map(this::auditView).toList()));
  }

  private synchronized ResponseEntity<?> commit(
      PolicySnapshot previous, PolicySnapshot next, PolicyAuditEntry entry) {
    if (!policyRegistry.referencesValid(next)) {
      return ResponseEntity.status(HttpStatus.CONFLICT)
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(
              createProblem(
                  "invalid-references",
                  "Conflict",
                  409,
                  "Policy references an unavailable plan resolver, missing adaptive signal provider, or active route"));
    }
    if (policyRegistry.getSnapshot().version() != previous.version()) {
      return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(
              createProblem(
                  "version-mismatch",
                  "Precondition Failed",
                  412,
                  "If-Match version mismatch. Current version: "
                      + policyRegistry.getSnapshot().version()));
    }
    if (broadcaster.isPresent()) {
      try {
        if (!broadcaster.get().commit(previous, next, entry, serializeQuietly(next.rawConfigs()))) {
          return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
              .contentType(MediaType.APPLICATION_PROBLEM_JSON)
              .body(
                  createProblem(
                      "version-mismatch",
                      "Precondition Failed",
                      412,
                      "Distributed revision commit conflicted with another writer"));
        }
      } catch (RuntimeException unavailable) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(
                createProblem(
                    "store-unavailable",
                    "Service Unavailable",
                    503,
                    "Unable to persist policy revision to Redis: " + unavailable.getMessage()));
      }
    }
    boolean applied = policyRegistry.updateSnapshot(next);
    if (!applied && broadcaster.isEmpty()) {
      return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(
              createProblem(
                  "version-mismatch", "Precondition Failed", 412, "If-Match version mismatch"));
    }
    auditLog.retainSnapshot(next);
    auditLog.record(entry);
    return null;
  }

  private Map<String, Object> createProblem(String type, String title, int status, String detail) {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("type", problemBaseUri + type);
    map.put("title", title);
    map.put("status", status);
    map.put("detail", detail);
    return map;
  }

  private String serializeQuietly(Object obj) {
    if (obj == null) return null;
    try {
      return objectMapper.writeValueAsString(obj);
    } catch (Exception e) {
      return String.valueOf(obj);
    }
  }

  // Preserve the storage format so existing Redis histories remain readable.
  private com.fasterxml.jackson.databind.node.ObjectNode auditView(PolicyAuditEntry entry) {
    com.fasterxml.jackson.databind.node.ObjectNode view = objectMapper.valueToTree(entry);
    for (String field : List.of("before", "after")) {
      String value = view.path(field).asText("");
      if (value.startsWith("{")) {
        try {
          view.set(field, objectMapper.readTree(value));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
          // Older entries may contain free-form text.
        }
      }
    }
    return view;
  }

  private ResponseEntity<?> checkVersion(String ifMatch, long version) {
    if (ifMatch == null || ifMatch.isBlank()) {
      return ResponseEntity.status(428)
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(
              createProblem(
                  "precondition-required",
                  "Precondition Required",
                  428,
                  "Header If-Match is required"));
    }
    String tag = ifMatch.trim();
    // Keep accepting the unquoted version used by existing clients.
    if (tag.equals("*") || tag.equals(Long.toString(version)) || tag.equals("\"" + version + "\""))
      return null;
    return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(
            createProblem(
                "version-mismatch",
                "Precondition Failed",
                412,
                "If-Match version mismatch. Current version: " + version));
  }
}
