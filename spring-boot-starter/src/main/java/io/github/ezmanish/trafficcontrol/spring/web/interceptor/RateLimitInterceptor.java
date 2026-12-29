package io.github.ezmanish.trafficcontrol.spring.web.interceptor;

import io.github.ezmanish.trafficcontrol.core.api.Decision;
import io.github.ezmanish.trafficcontrol.core.api.Policy;
import io.github.ezmanish.trafficcontrol.core.api.RateLimitEngine;
import io.github.ezmanish.trafficcontrol.core.api.RequestContext;
import io.github.ezmanish.trafficcontrol.core.spi.PlanResolver;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitContext;
import io.github.ezmanish.trafficcontrol.core.spi.RateLimitStore;
import io.github.ezmanish.trafficcontrol.spring.autoconfigure.TrafficControlProperties;
import io.github.ezmanish.trafficcontrol.spring.web.admin.PolicyAdminController;
import io.github.ezmanish.trafficcontrol.spring.web.policy.CompiledPolicy;
import io.github.ezmanish.trafficcontrol.spring.web.policy.PolicyRegistry;
import io.github.ezmanish.trafficcontrol.spring.web.proxy.ClientIpResolver;
import io.github.ezmanish.trafficcontrol.spring.web.resolver.CompositeKeyResolverService;
import io.github.ezmanish.trafficcontrol.spring.web.resolver.MissingIdentityException;
import io.github.ezmanish.trafficcontrol.spring.web.response.ProblemDetailsResponseWriter;
import io.github.ezmanish.trafficcontrol.spring.web.response.RateLimitHeaderWriter;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.UrlPathHelper;

/**
 * Spring MVC HandlerInterceptor that intercepts controller requests, evaluates rate limit policies,
 * sets response headers, enforces concurrency limits, and writes RFC 9457 Problem Details on
 * rejection.
 */
public class RateLimitInterceptor implements AsyncHandlerInterceptor, AutoCloseable {

  private static final boolean HAS_CLAIM_ACCESSOR =
      org.springframework.util.ClassUtils.isPresent(
          "org.springframework.security.oauth2.core.ClaimAccessor",
          RateLimitInterceptor.class.getClassLoader());

  public static final String PERMIT_ID_ATTR = "trafficcontrol.permit.id";
  public static final String PERMIT_KEY_ATTR = "trafficcontrol.permit.key";
  public static final String PERMIT_POLICY_ATTR = "trafficcontrol.permit.policy";
  private static final String TELEMETRY_START_ATTR = "trafficcontrol.telemetry.start";

  private final ScheduledThreadPoolExecutor renewals =
      new ScheduledThreadPoolExecutor(
          1, Thread.ofPlatform().daemon().name("trafficcontrol-leases").factory());

  public void close() {
    renewals.shutdownNow();
  }

  private final TrafficControlProperties properties;
  private final PolicyRegistry policyRegistry;
  private final RateLimitEngine rateLimitEngine;
  private final RateLimitStore rateLimitStore;
  private final ClientIpResolver clientIpResolver;
  private final CompositeKeyResolverService keyResolverService;
  private final RateLimitHeaderWriter headerWriter;
  private final ProblemDetailsResponseWriter problemWriter;
  private final Map<String, PlanResolver> planResolvers;
  private final HttpAdaptiveTelemetry adaptiveTelemetry;

  public RateLimitInterceptor(
      TrafficControlProperties properties,
      PolicyRegistry policyRegistry,
      RateLimitEngine rateLimitEngine,
      RateLimitStore rateLimitStore,
      ClientIpResolver clientIpResolver,
      CompositeKeyResolverService keyResolverService,
      RateLimitHeaderWriter headerWriter,
      ProblemDetailsResponseWriter problemWriter,
      Map<String, PlanResolver> planResolvers) {
    this(
        properties,
        policyRegistry,
        rateLimitEngine,
        rateLimitStore,
        clientIpResolver,
        keyResolverService,
        headerWriter,
        problemWriter,
        planResolvers,
        null);
  }

  public RateLimitInterceptor(
      TrafficControlProperties properties,
      PolicyRegistry policyRegistry,
      RateLimitEngine rateLimitEngine,
      RateLimitStore rateLimitStore,
      ClientIpResolver clientIpResolver,
      CompositeKeyResolverService keyResolverService,
      RateLimitHeaderWriter headerWriter,
      ProblemDetailsResponseWriter problemWriter,
      Map<String, PlanResolver> planResolvers,
      HttpAdaptiveTelemetry adaptiveTelemetry) {
    renewals.setRemoveOnCancelPolicy(true);
    this.properties = properties;
    this.policyRegistry = policyRegistry;
    this.rateLimitEngine = rateLimitEngine;
    this.rateLimitStore = rateLimitStore;
    this.clientIpResolver = clientIpResolver;
    this.keyResolverService = keyResolverService;
    this.headerWriter = headerWriter;
    this.problemWriter = problemWriter;
    this.planResolvers = planResolvers != null ? planResolvers : Map.of();
    this.adaptiveTelemetry = adaptiveTelemetry;
  }

  @Override
  public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
      throws Exception {
    if (!properties.isEnabled()) {
      return true;
    }

    if (!(handler instanceof HandlerMethod handlerMethod)) {
      return true;
    }

    if (PolicyAdminController.class.isAssignableFrom(handlerMethod.getBeanType())) {
      if (request.getUserPrincipal() == null) {
        response.sendError(401);
        return false;
      }
      if (!request.isUserInRole(properties.getAdmin().getRole())) {
        response.sendError(403);
        return false;
      }
      if (rateLimitEngine == null || keyResolverService == null) {
        return true;
      }
    }
    DispatcherType dispatcherType = request.getDispatcherType();
    if (dispatcherType == DispatcherType.ASYNC
        && Boolean.TRUE.equals(request.getAttribute("trafficcontrol.admitted"))) {
      return true;
    }
    if (dispatcherType != DispatcherType.REQUEST) {
      return true;
    }
    if (adaptiveTelemetry != null && request.getAttribute(TELEMETRY_START_ATTR) == null) {
      request.setAttribute(TELEMETRY_START_ATTR, System.nanoTime());
      adaptiveTelemetry.onRequestStart();
    }
    String requestUri = UrlPathHelper.defaultInstance.getLookupPathForRequest(request);
    String httpMethod = request.getMethod();

    Optional<CompiledPolicy> policyOpt =
        policyRegistry.resolvePolicy(handlerMethod, requestUri, httpMethod);
    if (policyOpt.isEmpty()) {
      return true;
    }

    CompiledPolicy compiled = policyOpt.get();
    Policy corePolicy = compiled.policy();

    // Build neutral RateLimitContext
    RateLimitContext rlContext = buildRateLimitContext(request, compiled);

    // Resolve subscription plan
    String plan = resolvePlan(compiled, rlContext);

    // Resolve client key
    Optional<String> clientKeyOpt;
    try {
      clientKeyOpt =
          keyResolverService.resolveKey(
              rlContext,
              compiled.keyType(),
              compiled.components(),
              compiled.apiKeyHeader(),
              compiled.claimName(),
              compiled.tenantSource(),
              compiled.tenantName(),
              compiled.keyResolverBean(),
              compiled.onMissingKey(),
              compiled.keyExpression());
    } catch (MissingIdentityException e) {
      // on-missing-key: REJECT -> 429 identity-required
      problemWriter.writeProblem(
          request, response, "identity-required", 429, null, corePolicy.name(), null);
      completeTelemetry(request, response, null);
      return false;
    }

    if (clientKeyOpt.isEmpty()) {
      // on-missing-key: SKIP -> proceed without rate limit
      return true;
    }

    String clientKey = clientKeyOpt.get();
    RequestContext reqCtx = new RequestContext(clientKey, corePolicy.name(), plan, 1L);

    Decision decision = rateLimitEngine.evaluate(reqCtx, corePolicy);

    // Write rate limit headers (if not degraded)
    headerWriter.writeHeaders(response, decision, properties.getHeaders());

    if (decision.allowed()) {
      request.setAttribute("trafficcontrol.admitted", true);
      if (decision.permitId() != null) {
        request.setAttribute(PERMIT_ID_ATTR, decision.permitId());
        request.setAttribute(PERMIT_KEY_ATTR, clientKey);
        request.setAttribute(PERMIT_POLICY_ATTR, corePolicy.name());
        if (corePolicy.concurrency() != null) {
          long ttl = corePolicy.concurrency().leaseTtl().toMillis();
          long interval = Math.max(1, ttl / 3);
          long deadline = System.nanoTime() + Duration.ofMinutes(10).toNanos();
          var task =
              renewals.scheduleWithFixedDelay(
                  () -> {
                    if (System.nanoTime() >= deadline) throw new CancellationException();
                    long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                    if (remaining < 1
                        || !rateLimitStore.renew(
                            clientKey,
                            corePolicy.name(),
                            decision.permitId(),
                            Math.min(ttl, remaining))) throw new CancellationException();
                  },
                  interval,
                  interval,
                  TimeUnit.MILLISECONDS);
          request.setAttribute("trafficcontrol.renewal", task);
        }
      }
      return true;
    }

    // Rejection handling
    String kind;
    int status = 429;
    if (decision.degraded()) {
      kind = "store-unavailable";
      status = properties.getFailClosedStatus();
    } else if ("concurrency".equals(decision.ruleId())) {
      kind = "concurrency-limit-exceeded";
    } else {
      kind = "rate-limit-exceeded";
    }

    long retryAfterSec =
        decision.retryAfter() != null && !decision.retryAfter().isZero()
            ? Math.max(1, (decision.retryAfter().toMillis() + 999) / 1000)
            : 1L;

    problemWriter.writeProblem(
        request, response, kind, status, retryAfterSec, decision.policyName(), decision.ruleId());
    completeTelemetry(request, response, null);
    return false;
  }

  @Override
  public void afterCompletion(
      HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
    release(request);
    completeTelemetry(request, response, ex);
  }

  @Override
  public void afterConcurrentHandlingStarted(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (request.getAttribute(PERMIT_ID_ATTR) == null
        && request.getAttribute(TELEMETRY_START_ATTR) == null) {
      return;
    }
    AsyncListener listener =
        new AsyncListener() {
          public void onComplete(AsyncEvent event) {
            release(request);
            completeTelemetry(request, response, null);
          }

          public void onError(AsyncEvent event) {
            release(request);
            completeTelemetry(request, response, event.getThrowable());
          }

          public void onTimeout(AsyncEvent event) {
            release(request);
            completeTelemetry(request, response, new java.util.concurrent.TimeoutException());
          }

          public void onStartAsync(AsyncEvent event) {
            event.getAsyncContext().addListener(this);
          }
        };
    try {
      request.getAsyncContext().addListener(listener);
    } catch (IllegalStateException completed) {
      release(request);
      completeTelemetry(request, response, completed);
    }
  }

  private void completeTelemetry(
      HttpServletRequest request, HttpServletResponse response, Throwable ex) {
    if (adaptiveTelemetry == null) {
      return;
    }
    Object startObj;
    synchronized (request) {
      startObj = request.getAttribute(TELEMETRY_START_ATTR);
      request.removeAttribute(TELEMETRY_START_ATTR);
    }
    if (startObj instanceof Long startNanos) {
      int status = response.getStatus();
      if (ex != null && status < 500) {
        status = 500;
      }
      adaptiveTelemetry.onRequestComplete(status, System.nanoTime() - startNanos);
    }
  }

  private void release(HttpServletRequest request) {
    Object permitId;
    synchronized (request) {
      permitId = request.getAttribute(PERMIT_ID_ATTR);
      request.removeAttribute(PERMIT_ID_ATTR);
      if (request.getAttribute("trafficcontrol.renewal") instanceof Future<?> renewal) {
        renewal.cancel(false);
        request.removeAttribute("trafficcontrol.renewal");
      }
    }
    Object key = request.getAttribute(PERMIT_KEY_ATTR);
    Object policy = request.getAttribute(PERMIT_POLICY_ATTR);

    if (permitId instanceof String pid && key instanceof String k && policy instanceof String pol) {
      try {
        rateLimitStore.release(k, pol, pid);
      } catch (Throwable ignored) {
        // Background release or lease TTL will clean up if this fails
      }
    }
  }

  RateLimitContext buildRateLimitContext(HttpServletRequest request, CompiledPolicy policy) {
    var user = request.getUserPrincipal();
    String principal = user != null ? user.getName() : null;
    String clientIp = clientIpResolver.resolveClientIp(request);

    Object bestPattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
    String routeTemplate = bestPattern instanceof String s ? s : request.getRequestURI();

    // Simple built-in keys only need the default plan claim. Keep the complete snapshot
    // for extensions, expressions, authenticated users and claim-based identities.
    if (usesSimpleKey(policy)) {
      if (user == null
          && request.getAttribute("claim.plan") == null
          && request.getAttribute("jwt.plan") == null) {
        return new RateLimitContext(
            null, clientIp, routeTemplate, request.getMethod(), Map.of(), Map.of(), Map.of());
      }
      return new RateLimitContext(
          principal,
          clientIp,
          routeTemplate,
          request.getMethod(),
          Map.of(),
          readClaims(request, user),
          Map.of());
    }
    return new RateLimitContext(
        principal,
        clientIp,
        routeTemplate,
        request.getMethod(),
        readHeaders(request),
        readClaims(request, user),
        Map.of());
  }

  private static Map<String, Object> readClaims(
      HttpServletRequest request, java.security.Principal user) {

    Map<String, Object> claims = new HashMap<>();
    // Extract claims from request attributes if JWT/OAuth2 populated them
    Enumeration<String> attrNames = request.getAttributeNames();
    if (attrNames != null) {
      while (attrNames.hasMoreElements()) {
        String attr = attrNames.nextElement();
        if (attr.startsWith("claim.") || attr.startsWith("jwt.")) {
          claims.put(attr.substring(attr.indexOf('.') + 1), request.getAttribute(attr));
        }
      }
    }

    if (HAS_CLAIM_ACCESSOR) {
      AuthenticatedClaims.copy(user, claims);
    }
    return claims;
  }

  private boolean usesSimpleKey(CompiledPolicy policy) {
    if (policy.planResolverBean() != null
        || policy.keyResolverBean() != null
        || (policy.keyExpression() != null && !policy.keyExpression().isBlank())
        || keyResolverService.getClass() != CompositeKeyResolverService.class
        || policy.keyType() == null) {
      return false;
    }
    return switch (policy.keyType()) {
      case IP, USER, GLOBAL, ENDPOINT -> true;
      default -> false;
    };
  }

  private static Map<String, String> readHeaders(HttpServletRequest request) {
    Map<String, String> headers = new HashMap<>();
    Enumeration<String> headerNames = request.getHeaderNames();
    if (headerNames != null) {
      while (headerNames.hasMoreElements()) {
        String name = headerNames.nextElement();
        headers.put(name.toLowerCase(Locale.ROOT), request.getHeader(name));
      }
    }
    return headers;
  }

  private static class AuthenticatedClaims {
    static void copy(java.security.Principal principal, Map<String, Object> claims) {
      if (principal instanceof org.springframework.security.core.Authentication authentication
          && authentication.isAuthenticated()
          && authentication.getPrincipal()
              instanceof org.springframework.security.oauth2.core.ClaimAccessor token)
        claims.putAll(token.getClaims());
    }
  }

  String resolvePlan(CompiledPolicy compiled, RateLimitContext ctx) {
    if (compiled.planResolverBean() != null
        && planResolvers.containsKey(compiled.planResolverBean())) {
      return planResolvers.get(compiled.planResolverBean()).resolvePlan(ctx).orElse(null);
    }
    if (compiled.planResolverBean() != null)
      throw new IllegalStateException("Unknown plan resolver: " + compiled.planResolverBean());
    return ctx.claim("plan").map(Object::toString).orElse(null);
  }
}
