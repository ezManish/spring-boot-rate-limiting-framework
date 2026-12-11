package io.github.ezmanish.trafficcontrol.spring.web.policy.update;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.validation.PolicyConfigValidator;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry;
import io.lettuce.core.cluster.api.sync.RedisClusterCommands;
import io.lettuce.core.pubsub.RedisPubSubListener;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Listens to Redis pub/sub channel tc:policies:channel for live policy updates (TC-070..075).
 * Validates snapshots before applying, rejecting malformed updates and keeping last-known-good
 * (TC-071). Ignores duplicate or older versions (TC-074) and provides sync method for polling
 * fallback (TC-073).
 */
public class RedisPolicyUpdateSubscriber implements RedisPubSubListener<String, String> {

  private static final Logger log = LoggerFactory.getLogger(RedisPolicyUpdateSubscriber.class);

  private final PolicyRegistry policyRegistry;
  private final RedisClusterCommands<String, String> commands;
  private final PolicyConfigValidator validator;
  private final ObjectMapper objectMapper;
  private StatefulRedisPubSubConnection<String, String> pubSubConnection;

  private final String key;
  private final java.util.concurrent.ExecutorService worker =
      java.util.concurrent.Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("trafficcontrol-policy-sync").factory());
  private final java.util.concurrent.atomic.AtomicBoolean pending =
      new java.util.concurrent.atomic.AtomicBoolean();

  public RedisPolicyUpdateSubscriber(
      PolicyRegistry registry,
      RedisClusterCommands<String, String> commands,
      PolicyConfigValidator validator,
      ObjectMapper mapper) {
    this(registry, commands, validator, mapper, "tc");
  }

  public RedisPolicyUpdateSubscriber(
      PolicyRegistry registry,
      RedisClusterCommands<String, String> commands,
      PolicyConfigValidator validator,
      ObjectMapper mapper,
      String namespace) {
    this.policyRegistry = registry;
    this.commands = commands;
    this.validator = validator == null ? new PolicyConfigValidator() : validator;
    this.objectMapper = mapper == null ? new ObjectMapper() : mapper;
    this.key = RedisPolicyUpdateBroadcaster.key(namespace);
  }

  public void subscribe(StatefulRedisPubSubConnection<String, String> connection) {
    pubSubConnection = connection;
    connection.addListener(this);
    connection.sync().subscribe(key + ":channel");
  }

  public void close() {
    if (pubSubConnection != null) pubSubConnection.close();
    worker.shutdownNow();
  }

  public void message(String channel, String message) {
    if (!(key + ":channel").equals(channel) || !pending.compareAndSet(false, true)) return;
    worker.execute(
        () -> {
          pending.set(false);
          pollAndSync();
        });
  }

  public boolean pollAndSync() {
    try {
      String json = commands.hget(key, "current");
      if (json == null) return false;
      PolicyRevision revision = objectMapper.readValue(json, PolicyRevision.class);
      if (revision.version() <= policyRegistry.getSnapshot().version()) return false;
      var props = new TrafficControlProperties();
      props.setPolicies(revision.policies());
      props.setRules(revision.rules());
      if (validator.validate(props).hasErrors()) return false;
      return policyRegistry.updateSnapshot(revision.compile(policyRegistry));
    } catch (Exception e) {
      log.warn("Unable to apply authoritative policy revision", e);
      return false;
    }
  }

  @Override
  public void message(String pattern, String channel, String message) {}

  @Override
  public void subscribed(String channel, long count) {}

  @Override
  public void psubscribed(String pattern, long count) {}

  @Override
  public void unsubscribed(String channel, long count) {}

  @Override
  public void punsubscribed(String pattern, long count) {}
}
