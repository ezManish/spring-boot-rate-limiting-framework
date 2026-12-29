# 21 — Adaptive Controller Specification

The controller is implemented. Its thresholds are initial tuning choices. Experiment E8 proposes comparing them with static limits.

## 1. Scope
Local per-instance controller. Scales **rate** limits of policies that opt in (`adaptive.enabled: true`). Does not scale concurrency limits and does not coordinate across instances (future work). Default OFF, with a global kill switch.

The Servlet starter supplies `HttpAdaptiveTelemetry` by default. The buffer is shared across policies. Supply an `AdaptiveSignalProvider` bean for policy-specific sampling. The engine samples on admission at most once every five seconds per policy. Missing samples keep the current factor. No data is sampled while the policy is idle.

## 2. Inputs (sampled every `T = 5 s`)

| Signal | Source | Smoothing |
|---|---|---|
| `cpu` | JVM process CPU load (`OperatingSystemMXBean`), 0..1 | EWMA α = 0.3 |
| `inflight_ratio` | in-flight HTTP requests / configured max threads (Tomcat) | EWMA α = 0.3 |
| `p95_ms` | 95th percentile of sampled MVC durations in milliseconds | bounded reservoir |
| `err5xx` | 5xx / total requests over the last interval (ignore if < 20 requests) | none |

The policy setting `adaptive.target-p95` defaults to 200 ms and must be at least 1 ms when enabled. Choose a value appropriate to the service.

## 3. Overload / Healthy Definitions (hysteresis)

| State | Condition |
|---|---|
| overloaded interval | any of: `cpu > 0.85`, `inflight_ratio > 0.80`, `p95_ms > target-p95`, `err5xx > 0.05` |
| healthy interval | all of: `cpu < 0.70`, `inflight_ratio < 0.60`, `p95_ms < 0.8 × target-p95`, `err5xx < 0.01` |
| neutral | otherwise (multiplier unchanged) |

A decrease needs **2 consecutive** overloaded intervals; an increase needs **6 consecutive** healthy intervals (30 s).

## 4. Control Law (AIMD)
```
m ∈ [m_min, 1.0], initial m = 1.0, m_min = adaptive.min-multiplier (default 0.25)
every T:
  if 2 consecutive overloaded and now ≥ cooldown_until:  m = max(m_min, m × 0.7);  reset overload streak; cooldown_until = now + 15 s
  else if 6 consecutive healthy:                          m = min(1.0, m + 0.05)
```
Effective limits: `R_eff = max(1, floor(R × m))`, `B_eff = max(1, floor(B × m))`; window unchanged. Applied by the engine when building the rule arguments; no Redis state is rewritten.

## 5. Safeguards
In 1.0.1 the current snapshot owns the adaptive controllers. A policy keeps its multiplier and cooldown across equivalent recompilations, unrelated updates and freeze changes. Removal, disabling, or a change to the minimum multiplier or target p95 retires its controller. A rollback uses the current state of matching controllers and does not restore historical telemetry.

Standalone engines keep the 4,096 most recently used unmanaged controller keys. Use `synchronizeAdaptivePolicies` with the full active set on each revision to retain active controllers independently of that limit.

Kill switch: `trafficcontrol.adaptive.enabled=false` (global) or per policy; `adaptive.freeze=true` pins the current `m`. Multiplier is never below `m_min` or above 1.0. A missing/NaN signal is treated as neutral and counted in `trafficcontrol.adaptive.signal_errors`.

## 6. Observability
Gauges: `trafficcontrol.adaptive.factor{policy}`, `trafficcontrol.adaptive.signal{policy,name}`; counters: `...adaptive.decreases`, `...adaptive.increases`. See the [meter reference](11_OBSERVABILITY.md).

## 7. Test targets
TC-090..093 plus: deterministic replay of a signal trace → expected multiplier trace (golden file); no oscillation under constant load at the threshold (cooldown + hysteresis); frozen/disabled behaviour identical to static.

## 8. Evaluation (E8)
Static vs adaptive under step, ramp and spike load; report goodput, p99, rejection rate, recovery time, oscillation count; report negative results.
