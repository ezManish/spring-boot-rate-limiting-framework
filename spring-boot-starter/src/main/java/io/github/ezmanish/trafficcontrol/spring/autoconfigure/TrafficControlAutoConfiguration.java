package io.github.ezmanish.trafficcontrol.spring.autoconfigure;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ezmanish.trafficcontrol.core.algorithm.RateLimitAlgorithmRegistry;
import io.github.ezmanish.trafficcontrol.core.api.DefaultRateLimitEngine;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitEngine;
import io.github.ezmanish.trafficcontrol.core.spi.*;
import io.github.ezmanish.trafficcontrol.spring.validation.InvalidConfigurationException;
import io.github.ezmanish.trafficcontrol.spring.validation.PolicyConfigValidator;
import io.github.ezmanish.trafficcontrol.spring.validation.ValidationResult;
import io.github.ezmanish.trafficcontrol.spring.web.interceptor.RateLimitInterceptor;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry;
import io.github.ezmanish.trafficcontrol.spring.web.proxy.ClientIpResolver;
import io.github.ezmanish.trafficcontrol.spring.web.resolver.CompositeKeyResolverService;
import io.github.ezmanish.trafficcontrol.spring.web.response.ProblemDetailsResponseWriter;
import io.github.ezmanish.trafficcontrol.spring.web.response.RateLimitHeaderWriter;
import io.github.ezmanish.trafficcontrol.store.local.LocalRateLimitStore;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Spring Boot AutoConfiguration for the TrafficControl rate limiting framework. */
@AutoConfiguration
@ConditionalOnProperty(
    prefix = "trafficcontrol",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@EnableConfigurationProperties(TrafficControlProperties.class)
public class TrafficControlAutoConfiguration {

  private static final Logger log = LoggerFactory.getLogger(TrafficControlAutoConfiguration.class);

  private static final class AlgorithmStringConverter
      implements org.springframework.core.convert.converter.Converter<
          String, io.github.ezmanish.trafficcontrol.core.api.Algorithm> {
    @Override
    public io.github.ezmanish.trafficcontrol.core.api.Algorithm convert(String source) {
      if (source == null || source.isBlank()) {
        return null;
      }
      return io.github.ezmanish.trafficcontrol.core.api.Algorithm.fromString(source);
    }
  }

  /**
   * Jackson module supporting {@link io.github.ezmanish.trafficcontrol.core.api.Algorithm} aliases
   * such as {@code LEAKY_BUCKET}.
   */
  public static com.fasterxml.jackson.databind.Module algorithmJacksonModule() {
    var module = new com.fasterxml.jackson.databind.module.SimpleModule("trafficcontrol-algorithm");
    module.addDeserializer(
        io.github.ezmanish.trafficcontrol.core.api.Algorithm.class,
        new com.fasterxml.jackson.databind.JsonDeserializer<>() {
          @Override
          public io.github.ezmanish.trafficcontrol.core.api.Algorithm deserialize(
              com.fasterxml.jackson.core.JsonParser p,
              com.fasterxml.jackson.databind.DeserializationContext ctxt)
              throws java.io.IOException {
            String value = p.getValueAsString();
            if (value == null || value.isBlank()) {
              return null;
            }
            try {
              return io.github.ezmanish.trafficcontrol.core.api.Algorithm.fromString(value);
            } catch (IllegalArgumentException e) {
              throw ctxt.weirdStringException(
                  value,
                  io.github.ezmanish.trafficcontrol.core.api.Algorithm.class,
                  e.getMessage());
            }
          }
        });
    return module;
  }

  @Bean
  @org.springframework.boot.context.properties.ConfigurationPropertiesBinding
  public static org.springframework.core.convert.converter.Converter<
          String, io.github.ezmanish.trafficcontrol.core.api.Algorithm>
      trafficControlAlgorithmConverter() {
    return new AlgorithmStringConverter();
  }

  @Bean
  @ConditionalOnClass(name = "com.fasterxml.jackson.databind.module.SimpleModule")
  public static com.fasterxml.jackson.databind.Module trafficControlAlgorithmModule() {
    return algorithmJacksonModule();
  }

  @Bean
  @ConditionalOnMissingBean
  public Clock trafficControlClock() {
    return Clock.system();
  }

  @Bean
  @ConditionalOnMissingBean
  public RateLimitAlgorithmRegistry trafficControlAlgorithmRegistry() {
    return new RateLimitAlgorithmRegistry();
  }

  @Bean
  @ConditionalOnMissingBean(RateLimitStore.class)
  @ConditionalOnProperty(
      prefix = "trafficcontrol",
      name = "store",
      havingValue = "local",
      matchIfMissing = true)
  public RateLimitStore localRateLimitStore(
      TrafficControlProperties properties, Clock clock, RateLimitAlgorithmRegistry registry) {
    var local = properties.getLocal();
    long maxKeys = local != null && local.getMaxKeys() > 0 ? local.getMaxKeys() : 100_000;
    java.time.Duration idleTtl =
        local != null && local.getIdleTtl() != null
            ? local.getIdleTtl()
            : java.time.Duration.ofMinutes(10);
    return new LocalRateLimitStore(maxKeys, idleTtl, registry, clock);
  }

  @Bean
  @ConditionalOnMissingBean(
      io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider.class)
  public io.github.ezmanish.trafficcontrol.spring.web.interceptor.HttpAdaptiveTelemetry
      trafficControlDefaultAdaptiveSignalProvider(org.springframework.core.env.Environment env) {
    int maxThreads = 200;
    try {
      String prop = env.getProperty("server.tomcat.threads.max");
      if (prop != null && !prop.isBlank()) {
        maxThreads = Math.max(1, Integer.parseInt(prop.trim()));
      }
    } catch (Exception ignored) {
      // Keep default 200 if unparseable
    }
    return new io.github.ezmanish.trafficcontrol.spring.web.interceptor.HttpAdaptiveTelemetry(
        maxThreads);
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(prefix = "trafficcontrol", name = "store", havingValue = "redis")
  @ConditionalOnClass(name = "io.lettuce.core.RedisClient")
  static class RedisStoreConfiguration {

    record Transport(
        io.lettuce.core.cluster.api.sync.RedisClusterCommands<String, String> commands,
        java.util.function.Supplier<
                io.lettuce.core.pubsub.StatefulRedisPubSubConnection<String, String>>
            notifications) {}

    static io.lettuce.core.RedisURI configureUri(
        String rawUrl, TrafficControlProperties.RedisConfig cfg) {
      io.lettuce.core.RedisURI uri = io.lettuce.core.RedisURI.create(rawUrl.trim());
      if (cfg != null) {
        if (cfg.getCommandTimeout() != null) {
          uri.setTimeout(cfg.getCommandTimeout());
        }
        if (cfg.isSsl()) {
          uri.setSsl(true);
        }
        if (cfg.getUsername() != null && !cfg.getUsername().isBlank()) {
          uri.setUsername(cfg.getUsername());
        }
        if (cfg.getPassword() != null && !cfg.getPassword().isEmpty()) {
          uri.setPassword(cfg.getPassword().toCharArray());
        }
      }
      return uri;
    }

    static io.lettuce.core.SocketOptions buildSocketOptions(
        TrafficControlProperties.RedisConfig cfg) {
      var builder = io.lettuce.core.SocketOptions.builder();
      if (cfg != null && cfg.getConnectTimeout() != null) {
        builder.connectTimeout(cfg.getConnectTimeout());
      }
      return builder.build();
    }

    static io.lettuce.core.TimeoutOptions buildTimeoutOptions(
        TrafficControlProperties.RedisConfig cfg) {
      if (cfg != null && cfg.getCommandTimeout() != null) {
        return io.lettuce.core.TimeoutOptions.enabled(cfg.getCommandTimeout());
      }
      return io.lettuce.core.TimeoutOptions.enabled();
    }

    // Imported through the Redis store configuration only.
    @ConditionalOnProperty(
        prefix = "trafficcontrol.redis",
        name = "cluster",
        havingValue = "false",
        matchIfMissing = true)
    static class Standalone {
      @Bean(destroyMethod = "shutdown")
      @ConditionalOnMissingBean
      public io.lettuce.core.RedisClient trafficControlRedisClient(
          TrafficControlProperties properties) {
        var cfg = properties.getRedis();
        String redisUrl =
            cfg != null && cfg.getUrl() != null ? cfg.getUrl() : "redis://localhost:6379";
        var client = io.lettuce.core.RedisClient.create(configureUri(redisUrl, cfg));
        client.setOptions(
            io.lettuce.core.ClientOptions.builder()
                .socketOptions(buildSocketOptions(cfg))
                .timeoutOptions(buildTimeoutOptions(cfg))
                .build());
        return client;
      }

      @Bean(destroyMethod = "close")
      ResilientStandaloneConnection trafficControlResilientStandaloneConnection(
          io.lettuce.core.RedisClient client) {
        return new ResilientStandaloneConnection(client);
      }

      @Bean
      Transport standaloneTransport(
          io.lettuce.core.RedisClient client, ResilientStandaloneConnection holder) {
        return new Transport(holder.commandsProxy(), client::connectPubSub);
      }
    }

    static final class ResilientStandaloneConnection implements AutoCloseable {
      private final io.lettuce.core.RedisClient client;
      private volatile io.lettuce.core.api.StatefulRedisConnection<String, String> connection;

      ResilientStandaloneConnection(io.lettuce.core.RedisClient client) {
        this.client = client;
        try {
          this.connection = client.connect();
        } catch (Exception e) {
          log.warn(
              "Initial Redis connection failed (will retry lazily on demand): {}", e.getMessage());
        }
      }

      private io.lettuce.core.api.sync.RedisCommands<String, String> ensureCommands() {
        var conn = this.connection;
        if (conn == null || !conn.isOpen()) {
          synchronized (this) {
            conn = this.connection;
            if (conn == null || !conn.isOpen()) {
              conn = client.connect();
              this.connection = conn;
            }
          }
        }
        return conn.sync();
      }

      @SuppressWarnings("unchecked")
      io.lettuce.core.cluster.api.sync.RedisClusterCommands<String, String> commandsProxy() {
        return (io.lettuce.core.cluster.api.sync.RedisClusterCommands<String, String>)
            java.lang.reflect.Proxy.newProxyInstance(
                ResilientStandaloneConnection.class.getClassLoader(),
                new Class<?>[] {io.lettuce.core.cluster.api.sync.RedisClusterCommands.class},
                (proxy, method, args) -> {
                  try {
                    return method.invoke(ensureCommands(), args);
                  } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                  }
                });
      }

      @Override
      public void close() {
        var conn = this.connection;
        if (conn != null) {
          conn.close();
        }
      }
    }

    // Imported through the Redis store configuration only.
    @ConditionalOnProperty(prefix = "trafficcontrol.redis", name = "cluster", havingValue = "true")
    static class Cluster {
      @Bean(destroyMethod = "shutdown")
      @ConditionalOnMissingBean
      io.lettuce.core.cluster.RedisClusterClient trafficControlClusterClient(
          TrafficControlProperties properties) {
        var cfg = properties.getRedis();
        String url = cfg.getUrl();
        if (url == null || url.isBlank()) {
          throw new IllegalArgumentException(
              "trafficcontrol.redis.url must identify at least one cluster seed");
        }
        List<io.lettuce.core.RedisURI> seeds =
            java.util.Arrays.stream(url.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(seed -> configureUri(seed, cfg))
                .toList();
        if (seeds.isEmpty()) {
          throw new IllegalArgumentException(
              "trafficcontrol.redis.url must identify at least one cluster seed");
        }
        var client = io.lettuce.core.cluster.RedisClusterClient.create(seeds);
        var refresh =
            io.lettuce.core.cluster.ClusterTopologyRefreshOptions.builder()
                .enableAllAdaptiveRefreshTriggers()
                .enablePeriodicRefresh(cfg.getTopologyRefreshPeriod())
                .build();
        client.setOptions(
            io.lettuce.core.cluster.ClusterClientOptions.builder()
                .topologyRefreshOptions(refresh)
                .socketOptions(buildSocketOptions(cfg))
                .timeoutOptions(buildTimeoutOptions(cfg))
                .build());
        return client;
      }

      @Bean(destroyMethod = "close")
      ResilientClusterConnection trafficControlResilientClusterConnection(
          io.lettuce.core.cluster.RedisClusterClient client) {
        return new ResilientClusterConnection(client);
      }

      @Bean(destroyMethod = "")
      @ConditionalOnMissingBean
      io.lettuce.core.cluster.api.StatefulRedisClusterConnection<String, String>
          trafficControlClusterConnection(ResilientClusterConnection holder) {
        return holder.connectionProxy();
      }

      @Bean
      Transport clusterTransport(
          io.lettuce.core.cluster.RedisClusterClient client, ResilientClusterConnection holder) {
        return new Transport(holder.commandsProxy(), client::connectPubSub);
      }
    }

    static final class ResilientClusterConnection implements AutoCloseable {
      private final io.lettuce.core.cluster.RedisClusterClient client;
      private volatile io.lettuce.core.cluster.api.StatefulRedisClusterConnection<String, String>
          connection;

      ResilientClusterConnection(io.lettuce.core.cluster.RedisClusterClient client) {
        this.client = client;
        try {
          this.connection = client.connect();
        } catch (Exception e) {
          log.warn(
              "Initial Redis Cluster connection failed (will retry lazily on demand): {}",
              e.getMessage());
        }
      }

      private io.lettuce.core.cluster.api.StatefulRedisClusterConnection<String, String>
          ensureConnection() {
        var conn = this.connection;
        if (conn == null || !conn.isOpen()) {
          synchronized (this) {
            conn = this.connection;
            if (conn == null || !conn.isOpen()) {
              conn = client.connect();
              this.connection = conn;
            }
          }
        }
        return conn;
      }

      @SuppressWarnings("unchecked")
      io.lettuce.core.cluster.api.StatefulRedisClusterConnection<String, String> connectionProxy() {
        return (io.lettuce.core.cluster.api.StatefulRedisClusterConnection<String, String>)
            java.lang.reflect.Proxy.newProxyInstance(
                ResilientClusterConnection.class.getClassLoader(),
                new Class<?>[] {io.lettuce.core.cluster.api.StatefulRedisClusterConnection.class},
                (proxy, method, args) -> {
                  String name = method.getName();
                  if ("close".equals(name) || "closeAsync".equals(name)) {
                    var conn = this.connection;
                    if (conn == null) {
                      return "closeAsync".equals(name)
                          ? java.util.concurrent.CompletableFuture.completedFuture(null)
                          : null;
                    }
                    return invoke(conn, method, args);
                  }
                  if ("isOpen".equals(name)) {
                    var conn = this.connection;
                    return conn != null && conn.isOpen();
                  }
                  return invoke(ensureConnection(), method, args);
                });
      }

      @SuppressWarnings("unchecked")
      io.lettuce.core.cluster.api.sync.RedisClusterCommands<String, String> commandsProxy() {
        return (io.lettuce.core.cluster.api.sync.RedisClusterCommands<String, String>)
            java.lang.reflect.Proxy.newProxyInstance(
                ResilientClusterConnection.class.getClassLoader(),
                new Class<?>[] {io.lettuce.core.cluster.api.sync.RedisClusterCommands.class},
                (proxy, method, args) -> invoke(ensureConnection().sync(), method, args));
      }

      private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args)
          throws Throwable {
        try {
          return method.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
          throw e.getCause();
        }
      }

      @Override
      public void close() {
        var conn = this.connection;
        if (conn != null) {
          conn.close();
          this.connection = null;
        }
      }
    }

    @Bean
    @ConditionalOnMissingBean(RateLimitStore.class)
    @ConditionalOnClass(name = "io.github.ezmanish.trafficcontrol.store.redis.RedisRateLimitStore")
    public RateLimitStore redisRateLimitStore(
        TrafficControlProperties properties, Transport transport) {
      var cbCfg = properties.getRedis().getCircuitBreaker();
      var breaker =
          cbCfg != null
              ? new io.github.ezmanish.trafficcontrol.store.redis.CircuitBreaker(
                  cbCfg.getFailureThreshold(),
                  cbCfg.getOpenDuration(),
                  properties.getRedis().getCommandTimeout())
              : null;
      return new io.github.ezmanish.trafficcontrol.store.redis.RedisRateLimitStore(
          transport.commands(), null, breaker, properties.getRedis().requireNamespace());
    }

    @Bean
    @ConditionalOnMissingBean(
        io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyUpdateBroadcaster.class)
    public io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyUpdateBroadcaster
        redisPolicyUpdateBroadcaster(
            TrafficControlProperties properties,
            Transport transport,
            Optional<ObjectMapper> objectMapper) {
      return new io.github.ezmanish.trafficcontrol.spring.web.policy.update
          .RedisPolicyUpdateBroadcaster(
          transport.commands(),
          objectMapper.orElse(null),
          properties.getRedis().requireNamespace());
    }

    @Bean
    @ConditionalOnMissingBean
    public io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyPollScheduler
        redisPolicyPollScheduler(
            TrafficControlProperties properties,
            PolicyRegistry policyRegistry,
            Transport transport,
            PolicyConfigValidator validator,
            Optional<ObjectMapper> objectMapper) {
      io.github.ezmanish.trafficcontrol.spring.web.policy.update.RedisPolicyUpdateSubscriber
          subscriber =
              new io.github.ezmanish.trafficcontrol.spring.web.policy.update
                  .RedisPolicyUpdateSubscriber(
                  policyRegistry,
                  transport.commands(),
                  validator,
                  objectMapper.orElse(null),
                  properties.getRedis().requireNamespace());
      java.time.Duration interval =
          properties.getAdmin() != null && properties.getAdmin().getPollInterval() != null
              ? properties.getAdmin().getPollInterval()
              : java.time.Duration.ofSeconds(30);
      return new io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyPollScheduler(
          subscriber, interval, () -> subscriber.ensureSubscribed(transport.notifications()));
    }
  }

  @Configuration(proxyBeanMethods = false)
  @org.springframework.context.annotation.Conditional(UnsupportedStoreCondition.class)
  static class MissingStoreConfiguration {
    @Bean
    @ConditionalOnMissingBean(RateLimitStore.class)
    public RateLimitStore missingStoreDiagnostics(TrafficControlProperties properties) {
      var result = new ValidationResult();
      String store = properties.getStore();
      if ("redis".equalsIgnoreCase(store)) {
        result.addError(
            "V-022",
            "trafficcontrol.store",
            "'store: redis' requires 'io.github.ezmanish:trafficcontrol-store-redis' on the classpath");
      } else {
        result.addError(
            "V-022",
            "trafficcontrol.store",
            "store must be 'local' or 'redis', got: '" + store + "'");
      }
      throw new InvalidConfigurationException(result);
    }
  }

  static final class UnsupportedStoreCondition
      implements org.springframework.context.annotation.Condition {
    @Override
    public boolean matches(
        org.springframework.context.annotation.ConditionContext context,
        org.springframework.core.type.AnnotatedTypeMetadata metadata) {
      String store = context.getEnvironment().getProperty("trafficcontrol.store", "local");
      if ("local".equalsIgnoreCase(store)) {
        return false;
      }
      if ("redis".equalsIgnoreCase(store)) {
        return !org.springframework.util.ClassUtils.isPresent(
            "io.github.ezmanish.trafficcontrol.store.redis.RedisRateLimitStore",
            context.getClassLoader());
      }
      return true;
    }
  }

  @Bean
  @ConditionalOnMissingBean
  public io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAuditLog
      trafficControlPolicyAuditLog() {
    return new io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAuditLog();
  }

  /** Preserves the 1.0.0 factory signature for callers using the default problem URI. */
  public io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAdminController
      trafficControlPolicyAdminController(
          PolicyRegistry policyRegistry,
          PolicyConfigValidator validator,
          io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAuditLog auditLog,
          Optional<
                  io.github.ezmanish.trafficcontrol.spring.web.policy.update
                      .PolicyUpdateBroadcaster>
              broadcaster,
          Optional<ObjectMapper> objectMapper,
          Optional<io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyPollScheduler>
              pollScheduler) {
    return trafficControlPolicyAdminController(
        new TrafficControlProperties(),
        policyRegistry,
        validator,
        auditLog,
        broadcaster,
        objectMapper,
        pollScheduler);
  }

  @Bean
  @ConditionalOnMissingBean
  @ConditionalOnProperty(prefix = "trafficcontrol.admin", name = "enabled", havingValue = "true")
  @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
  public io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAdminController
      trafficControlPolicyAdminController(
          TrafficControlProperties properties,
          PolicyRegistry policyRegistry,
          PolicyConfigValidator validator,
          io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAuditLog auditLog,
          Optional<
                  io.github.ezmanish.trafficcontrol.spring.web.policy.update
                      .PolicyUpdateBroadcaster>
              broadcaster,
          Optional<ObjectMapper> objectMapper,
          Optional<io.github.ezmanish.trafficcontrol.spring.web.policy.update.PolicyPollScheduler>
              pollScheduler) {
    Optional<Runnable> preSync = pollScheduler.map(s -> s::syncNow);
    return new io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAdminController(
        policyRegistry,
        validator,
        auditLog,
        broadcaster,
        objectMapper.orElse(null),
        preSync,
        properties.getProblem() == null ? null : properties.getProblem().getBaseUri());
  }

  @Bean
  @ConditionalOnMissingBean
  @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
  public io.github.ezmanish.trafficcontrol.spring.actuator.RateLimitHealthIndicator
      trafficControlHealthIndicator(
          TrafficControlProperties properties,
          PolicyRegistry policyRegistry,
          RateLimitStore rateLimitStore) {
    return new io.github.ezmanish.trafficcontrol.spring.actuator.RateLimitHealthIndicator(
        properties, policyRegistry, rateLimitStore);
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(name = "io.github.ezmanish.trafficcontrol.metrics.TrafficControlMetrics")
  static class MetricsConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public io.github.ezmanish.trafficcontrol.metrics.TrafficControlMetrics trafficControlMetrics(
        PolicyRegistry policies,
        RateLimitStore store,
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meterRegistryProvider) {
      io.micrometer.core.instrument.MeterRegistry registry =
          meterRegistryProvider.getIfAvailable(
              io.micrometer.core.instrument.simple.SimpleMeterRegistry::new);
      var metrics =
          new io.github.ezmanish.trafficcontrol.metrics.TrafficControlMetrics(
              registry, () -> policies.getSnapshot().version());
      store
          .breakerGauge()
          .ifPresent(gauge -> metrics.registerCircuitBreakerGauge("redis", gauge::getAsInt));
      return metrics;
    }

    @Bean
    @ConditionalOnMissingBean
    public io.github.ezmanish.trafficcontrol.metrics.MetricsDecisionListener
        trafficControlMetricsListener(
            io.github.ezmanish.trafficcontrol.metrics.TrafficControlMetrics metrics) {
      return new io.github.ezmanish.trafficcontrol.metrics.MetricsDecisionListener(metrics);
    }

    @Bean
    @ConditionalOnMissingBean
    public io.github.ezmanish.trafficcontrol.metrics.DecisionLoggerListener
        trafficControlDecisionLoggerListener() {
      return new io.github.ezmanish.trafficcontrol.metrics.DecisionLoggerListener();
    }

    @Bean
    @ConditionalOnMissingBean
    public io.github.ezmanish.trafficcontrol.metrics.MetricsAdaptiveListener
        trafficControlAdaptiveMetricsListener(
            io.github.ezmanish.trafficcontrol.metrics.TrafficControlMetrics metrics) {
      return new io.github.ezmanish.trafficcontrol.metrics.MetricsAdaptiveListener(metrics);
    }
  }

  @Bean
  @ConditionalOnMissingBean
  public RateLimitEngine trafficControlRateLimitEngine(
      TrafficControlProperties properties,
      RateLimitStore store,
      Clock clock,
      Optional<FailureStrategy> failureStrategy,
      List<DecisionListener> listeners,
      Optional<io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider> signals,
      List<io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveEventListener>
          adaptiveListeners) {
    boolean globalAdaptive =
        properties.getAdaptive() == null || properties.getAdaptive().isEnabled();
    return new DefaultRateLimitEngine(
        store,
        clock,
        failureStrategy.orElse(FailureStrategy.defaultStrategy()),
        listeners,
        signals.orElse(null),
        globalAdaptive,
        adaptiveListeners);
  }

  @Bean
  @ConditionalOnMissingBean
  public ClientIpResolver trafficControlClientIpResolver(TrafficControlProperties properties) {
    List<String> validCidrs =
        properties.getTrustedProxies() == null
            ? List.of()
            : properties.getTrustedProxies().stream()
                .filter(io.github.ezmanish.trafficcontrol.spring.web.proxy.CidrMatcher::isValidCidr)
                .toList();
    return new ClientIpResolver(validCidrs);
  }

  @Bean
  @ConditionalOnMissingBean
  public CompositeKeyResolverService trafficControlCompositeKeyResolverService(
      Optional<Map<String, RateLimitKeyResolver>> customResolvers) {
    return new CompositeKeyResolverService(customResolvers.orElse(Map.of()));
  }

  @Bean
  @ConditionalOnMissingBean
  public PolicyRegistry trafficControlPolicyRegistry(TrafficControlProperties properties) {
    return PolicyRegistry.forStartup(properties);
  }

  @Bean
  @ConditionalOnMissingBean
  public RateLimitHeaderWriter trafficControlRateLimitHeaderWriter(Clock clock) {
    return new RateLimitHeaderWriter(clock);
  }

  @Bean
  @ConditionalOnMissingBean
  public ProblemDetailsResponseWriter trafficControlProblemDetailsResponseWriter(
      TrafficControlProperties properties, Optional<ObjectMapper> objectMapper) {
    return new ProblemDetailsResponseWriter(objectMapper.orElse(null), properties.getProblem());
  }

  @Bean
  @ConditionalOnMissingBean
  public PolicyConfigValidator trafficControlPolicyConfigValidator() {
    return new PolicyConfigValidator();
  }

  @Bean
  @ConditionalOnMissingBean
  @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
  public RateLimitInterceptor trafficControlRateLimitInterceptor(
      TrafficControlProperties properties,
      PolicyRegistry policyRegistry,
      RateLimitEngine rateLimitEngine,
      RateLimitStore rateLimitStore,
      ClientIpResolver clientIpResolver,
      CompositeKeyResolverService keyResolverService,
      RateLimitHeaderWriter headerWriter,
      ProblemDetailsResponseWriter problemWriter,
      Optional<Map<String, PlanResolver>> planResolvers,
      ObjectProvider<io.github.ezmanish.trafficcontrol.spring.web.interceptor.HttpAdaptiveTelemetry>
          adaptiveTelemetry) {
    return new RateLimitInterceptor(
        properties,
        policyRegistry,
        rateLimitEngine,
        rateLimitStore,
        clientIpResolver,
        keyResolverService,
        headerWriter,
        problemWriter,
        planResolvers.orElse(Map.of()),
        adaptiveTelemetry.getIfAvailable());
  }

  @Bean
  @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
  public WebMvcConfigurer trafficControlWebMvcConfigurer(RateLimitInterceptor interceptor) {
    return new WebMvcConfigurer() {
      @Override
      public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor).addPathPatterns("/**");
      }
    };
  }

  @Bean
  public SmartInitializingSingleton trafficControlStartupValidator(
      TrafficControlProperties properties,
      PolicyConfigValidator validator,
      ApplicationContext applicationContext) {
    return () -> {
      boolean hasSecurity =
          properties.getAdmin() != null
              && properties.getAdmin().isEnabled()
              && org.springframework.util.ClassUtils.isPresent(
                  "org.springframework.security.web.SecurityFilterChain",
                  applicationContext.getClassLoader())
              && AdminSecurity.covers(applicationContext, properties.getAdmin().getBasePath());
      ValidationResult result =
          validator.validate(properties, hasSecurity, applicationContext.getEnvironment());

      PolicyRegistry registry = applicationContext.getBean(PolicyRegistry.class);
      List<HandlerMethod> discoveredHandlers = new java.util.ArrayList<>();
      // Scan handler mappings for annotations
      try {
        for (RequestMappingHandlerMapping mapping :
            applicationContext.getBeansOfType(RequestMappingHandlerMapping.class).values()) {
          Map<org.springframework.web.servlet.mvc.method.RequestMappingInfo, HandlerMethod>
              handlerMethods = mapping.getHandlerMethods();
          for (HandlerMethod hm : handlerMethods.values()) {
            discoveredHandlers.add(hm);
            validator.validateClass(hm.getBeanType(), properties.getPolicies(), result);
            validator.validateMethod(
                hm.getMethod(), hm.getBeanType(), properties.getPolicies(), result);
          }
        }
      } catch (org.springframework.beans.factory.NoSuchBeanDefinitionException ignored) {
        // Non-web application
      }

      // Print warnings
      for (var warn : result.getWarnings()) {
        log.warn("[{}] {}: {}", warn.code(), warn.path(), warn.message());
      }

      if (result.hasErrors()) {
        throw new InvalidConfigurationException(result);
      }

      registry.ensureInitialSnapshotCompiled();
      if (applicationContext.getBean(RateLimitEngine.class)
          instanceof DefaultRateLimitEngine engine) {
        registry.bindAdaptiveEngine(engine);
      }
      for (HandlerMethod hm : discoveredHandlers) {
        registry.registerReferences(hm);
      }
      registry.setAdaptiveAvailable(
          !applicationContext
              .getBeansOfType(
                  io.github.ezmanish.trafficcontrol.core.adaptive.AdaptiveSignalProvider.class)
              .isEmpty());
      registry.setAvailablePlanResolvers(
          applicationContext.getBeansOfType(PlanResolver.class).keySet());
    };
  }

  // Isolate the optional Spring Security dependency. Check representative routes at
  // startup, and still enforce authentication and role on each real admin request.
  static class AdminSecurity {
    static boolean covers(ApplicationContext context, String prefix) {
      var chains =
          context
              .getBeanProvider(org.springframework.security.web.SecurityFilterChain.class)
              .orderedStream()
              .toList();
      if (chains.isEmpty()) return false;
      var proxy = new org.springframework.security.web.FilterChainProxy(chains);
      prefix = prefix.replaceFirst("/+$", "");
      for (String route :
          java.util.List.of("/policies", "/policies/example", "/audit", "/rollback")) {
        var filters = proxy.getFilters(prefix + route);
        if (filters == null || filters.isEmpty()) return false;
      }
      return true;
    }
  }
}
