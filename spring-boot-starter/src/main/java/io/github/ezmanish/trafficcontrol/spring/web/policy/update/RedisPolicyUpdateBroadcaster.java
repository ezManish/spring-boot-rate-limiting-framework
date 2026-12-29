package io.github.ezmanish.trafficcontrol.spring.web.policy.update;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAuditEntry;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicySnapshot;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.cluster.api.sync.RedisClusterCommands;
import java.util.*;

public class RedisPolicyUpdateBroadcaster implements PolicyUpdateBroadcaster, PolicyHistory {
  private final RedisClusterCommands<String, String> commands;
  private final ObjectMapper mapper;
  private final String key;
  // Admin failures must not open the admission breaker (or vice versa).
  private final io.github.ezmanish.trafficcontrol.store.redis.CircuitBreaker writeBreaker =
      new io.github.ezmanish.trafficcontrol.store.redis.CircuitBreaker();
  private String commitSha;
  private static final String COMMIT =
      """
    local version = redis.call('HGET', KEYS[1], 'version') or '1'
    if version ~= ARGV[1] then return 0 end
    redis.call('HSET',KEYS[1], 'version',ARGV[2], 'current',ARGV[3], 'r:'..ARGV[2],ARGV[3])
    if ARGV[1]=='1' and ARGV[4]~='' then redis.call('HSET',KEYS[1],'r:1',ARGV[4]) end
    redis.call('HDEL',KEYS[1],'r:'..(tonumber(ARGV[2])-20))
    redis.call('LPUSH',KEYS[2],ARGV[5])
    redis.call('LTRIM',KEYS[2],0,9999)
    redis.call('PUBLISH',ARGV[6],ARGV[2])
    return 1
    """;

  static String key(String namespace) {
    return "tc:{" + namespace + "}:policies";
  }

  public RedisPolicyUpdateBroadcaster(
      RedisClusterCommands<String, String> commands, ObjectMapper mapper) {
    this(commands, mapper, "tc");
  }

  public RedisPolicyUpdateBroadcaster(
      RedisClusterCommands<String, String> commands, ObjectMapper mapper, String namespace) {
    this.commands = commands;
    this.mapper =
        (mapper == null ? new ObjectMapper() : mapper.copy())
            .findAndRegisterModules()
            .registerModule(
                io.github.ezmanish.trafficcontrol.spring.autoconfigure
                    .TrafficControlAutoConfiguration.algorithmJacksonModule());
    this.key = key(namespace);
  }

  public boolean commit(
      PolicySnapshot previous, PolicySnapshot next, PolicyAuditEntry entry, String ignored) {
    return writeRevision(previous.version(), PolicyRevision.from(previous), next, entry);
  }

  private boolean writeRevision(
      long expected, PolicyRevision previous, PolicySnapshot next, PolicyAuditEntry entry) {
    if (next.version() != expected + 1)
      throw new IllegalArgumentException("Policy revision must advance by one");
    try {
      String[] keys = {key, key + ":audit"};
      String[] args = {
        Long.toString(expected),
        Long.toString(next.version()),
        mapper.writeValueAsString(PolicyRevision.from(next)),
        previous == null ? "" : mapper.writeValueAsString(previous),
        mapper.writeValueAsString(entry),
        key + ":channel"
      };
      return runCommit(keys, args);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalArgumentException("Invalid revision", e);
    }
  }

  public Optional<PolicyRevision> retained(long version) {
    String json = commands.hget(key, "r:" + version);
    return json == null ? Optional.empty() : Optional.of(read(json, PolicyRevision.class));
  }

  public List<PolicyAuditEntry> audit(int limit) {
    if (limit <= 0) return List.of();
    return commands.lrange(key + ":audit", 0, Math.min(limit, 10000) - 1).stream()
        .map(json -> read(json, PolicyAuditEntry.class))
        .toList();
  }

  private <T> T read(String json, Class<T> type) {
    try {
      return mapper.readValue(json, type);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("Invalid stored revision", e);
    }
  }

  public void broadcastUpdate(PolicySnapshot next, String json) {
    long expected = next.version() - 1;
    var entry =
        new PolicyAuditEntry(
            UUID.randomUUID().toString(),
            next.version(),
            next.updatedAt(),
            next.updatedBy(),
            "PUBLISH",
            "all",
            null,
            json);
    var previous = retained(expected);
    if (expected == 1 && previous.isEmpty()) {
      throw new IllegalStateException(
          "Use commit(previous, next, entry, json) to seed revision 1 before broadcasting");
    }
    if (!writeRevision(expected, previous.orElse(null), next, entry))
      throw new ConcurrentModificationException("A different revision is already committed");
  }

  private synchronized boolean runCommit(String[] keys, String[] args) {
    if (!writeBreaker.allowRequest())
      throw new IllegalStateException("Redis policy writer is unavailable");
    try {
      if (commitSha == null) commitSha = commands.digest(COMMIT);
      Long result;
      try {
        result = commands.evalsha(commitSha, ScriptOutputType.INTEGER, keys, args);
      } catch (io.lettuce.core.RedisCommandExecutionException failure) {
        if (failure.getMessage() == null
            || !failure.getMessage().toUpperCase(Locale.ROOT).startsWith("NOSCRIPT")) throw failure;
        // EVAL routes to the owning primary and primes that node's script cache.
        result = commands.eval(COMMIT, ScriptOutputType.INTEGER, keys, args);
      }
      writeBreaker.recordSuccess();
      return Long.valueOf(1).equals(result);
    } catch (RuntimeException failure) {
      writeBreaker.recordFailure();
      throw failure;
    }
  }
}
