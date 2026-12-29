package io.github.ezmanish.trafficcontrol.spring.web.policy.update;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.validation.PolicyConfigValidator;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry;
import io.lettuce.core.RedisException;
import io.lettuce.core.cluster.api.sync.RedisClusterCommands;
import io.lettuce.core.pubsub.RedisPubSubListener;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import java.util.function.Supplier;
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
  private volatile StatefulRedisPubSubConnection<String, String> pubSubConnection;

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
    this.objectMapper =
        (mapper == null ? new ObjectMapper() : mapper.copy())
            .findAndRegisterModules()
            .registerModule(
                io.github.ezmanish.trafficcontrol.spring.autoconfigure
                    .TrafficControlAutoConfiguration.algorithmJacksonModule());
    this.key = RedisPolicyUpdateBroadcaster.key(namespace);
  }

  public synchronized void subscribe(StatefulRedisPubSubConnection<String, String> connection) {
    if (pubSubConnection != null && pubSubConnection != connection && pubSubConnection.isOpen()) {
      pubSubConnection.close();
    }
    pubSubConnection = null;
    try {
      connection.addListener(this);
      connection.sync().subscribe(key + ":channel");
      pubSubConnection = connection;
    } catch (RuntimeException failure) {
      connection.close();
      throw failure;
    }
  }

  public boolean isSubscribed() {
    var conn = pubSubConnection;
    return conn != null && conn.isOpen();
  }

  public synchronized void ensureSubscribed(
      Supplier<StatefulRedisPubSubConnection<String, String>> connector) {
    if (connector == null) return;
    if (isSubscribed()) {
      try {
        // isOpen alone cannot detect a silent network drop. Only ping on the poll thread.
        pubSubConnection.sync().ping();
        return;
      } catch (RedisException disconnected) {
        log.debug("Redis Pub/Sub heartbeat failed, reconnecting", disconnected);
      }
    }
    try {
      subscribe(connector.get());
      log.info("Subscribed to Redis Pub/Sub policy channel {}:channel", key);
    } catch (Exception e) {
      log.debug("Redis Pub/Sub subscription deferred (relying on poller): {}", e.getMessage());
    }
  }

  public synchronized void close() {
    if (pubSubConnection != null) {
      pubSubConnection.close();
      pubSubConnection = null;
    }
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
    } catch (RedisException e) {
      log.warn("Unable to sync policy revision from Redis: {}", e.getMessage());
      log.debug("Redis policy sync exception", e);
      return false;
    } catch (Exception e) {
      log.warn("Unable to apply authoritative policy revision: {}", e.getMessage());
      log.debug("Policy revision apply failure", e);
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
