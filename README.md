# RateGuard --- Distributed API Rate Limiting Platform

> **Architecture, implementation and operations guide**\
> Repository: <https://github.com/coder-stat920715/rateguard>\
> Stack: Java 21 · Spring Boot 3.5.x · Spring Cloud Gateway · Redis 7 ·
> PostgreSQL · Kafka · React · Prometheus · Grafana

RateGuard is an educational, production-oriented reference
implementation of distributed API rate limiting for a multi-user,
multi-tenant microservices platform. It demonstrates global and scoped
quotas, multiple rate-limiting algorithms, atomic Redis Lua execution,
JWT-based identity, dynamic policy distribution, asynchronous telemetry,
operational dashboards and failure handling.

This document describes the architecture represented by the repository
and its documented implementation. It distinguishes **implemented
behavior**, **design intent / target**, and **known limitations**.
Performance targets in this document are engineering objectives, not
measured benchmark claims.

------------------------------------------------------------------------

## Table of contents

-   [1. Executive summary](#1-executive-summary)
-   [2. Business problem and
    requirements](#2-business-problem-and-requirements)
-   [3. The Four C's --- C4 architecture
    model](#3-the-four-cs--c4-architecture-model)
    -   [3.1 Context](#31-level-1-system-context)
    -   [3.2 Containers](#32-level-2-container-view)
    -   [3.3 Components](#33-level-3-component-view)
    -   [3.4 Code](#34-level-4-code-view)
-   [4. High-Level Design (HLD)](#4-high-level-design-hld)
-   [5. Low-Level Design (LLD)](#5-low-level-design-lld)
-   [6. Component specifications --- six required
    dimensions](#6-component-specifications--six-required-dimensions)
-   [7. Rate-limit scopes and policy
    composition](#7-rate-limit-scopes-and-policy-composition)
-   [8. Rate-limiting algorithms --- implementation and
    walkthroughs](#8-rate-limiting-algorithms--implementation-and-walkthroughs)
-   [9. End-to-end request workflows](#9-end-to-end-request-workflows)
-   [10. Dynamic policy lifecycle](#10-dynamic-policy-lifecycle)
-   [11. Redis data model and
    atomicity](#11-redis-data-model-and-atomicity)
-   [12. Security](#12-security)
-   [13. HTTP behavior and API
    contract](#13-http-behavior-and-api-contract)
-   [14. Java and microservices design
    patterns](#14-java-and-microservices-design-patterns)
-   [15. Reliability and failure
    handling](#15-reliability-and-failure-handling)
-   [16. Running the project](#16-running-the-project)
-   [17. Testing strategy](#17-testing-strategy)
-   [18. Performance testing](#18-performance-testing)
-   [19. Monitoring and observability](#19-monitoring-and-observability)
-   [20. Production deployment
    considerations](#20-production-deployment-considerations)
-   [21. Verification status and known
    limitations](#21-verification-status-and-known-limitations)
-   [22. Repository map and further
    documentation](#22-repository-map-and-further-documentation)
-   [23. Suggested architecture interview
    walkthrough](#23-suggested-architecture-interview-walkthrough)

------------------------------------------------------------------------

# 1. Executive summary

RateGuard places rate-limit enforcement at the **Spring Cloud Gateway**,
before a request reaches an application microservice. The gateway
authenticates the caller, establishes trusted identity attributes,
resolves every applicable policy, asks Redis to make an atomic admission
decision, and either routes the request or returns a rate-limit
response.

The important architectural decision is that **rate-limit state is
shared in Redis rather than held in each gateway JVM**. Therefore,
adding gateway replicas does not independently multiply a user's quota.
The Lua scripts use Redis `TIME`, avoiding disagreements caused by clock
drift between gateway instances.

### Main capabilities

-   Global, tenant, service, customer, user, plan, IP and API-specific
    policy scopes.
-   BASIC, PREMIUM and ENTERPRISE plan examples.
-   Token Bucket, Leaky Bucket meter, Leaky Bucket queue, Fixed Window,
    Sliding Window Log and Sliding Window Counter implementations.
-   Atomic multi-policy evaluation for the supported non-queue policy
    batch.
-   JWT RS256 validation and trusted identity propagation.
-   Dynamic policy CRUD, versioning, Kafka change notifications and
    periodic version polling.
-   PostgreSQL persistence, Kafka event processing, Prometheus metrics,
    Grafana dashboards and a React admin console.
-   Redis timeout, bulkhead, circuit-breaker and per-API
    fail-open/fail-closed behavior.

### Key design principle

A request must pass **all applicable policies**. A per-user limit alone
cannot protect the whole platform; a global limit alone cannot guarantee
fairness. RateGuard combines both, plus additional scopes for tenant,
plan, API, IP and service protection.

------------------------------------------------------------------------

# 2. Business problem and requirements

An API platform can fail in several ways:

1.  One buggy or malicious client consumes the platform's entire request
    budget.
2.  Anonymous login or registration endpoints are attacked before a user
    identity exists.
3.  A payment endpoint overwhelms a downstream payment processor.
4.  One tenant consumes shared infrastructure capacity needed by other
    tenants.
5.  A deployment adds more gateway instances and accidentally multiplies
    limits if counters are local.
6.  Operators need to change quotas without restarting every gateway.
7.  Redis or Kafka becomes unavailable and the rate limiter must degrade
    deliberately rather than silently.

RateGuard addresses these with independent policy dimensions,
centralized Redis state, gateway enforcement, dynamic configuration and
explicit fallback modes.

## 2.1 Example business policy

  -----------------------------------------------------------------------
  Policy dimension        Example                 Business reason
  ----------------------- ----------------------- -----------------------
  Global                  10,000 requests/second  Protects shared
                          across the platform     infrastructure

  Per-user                A user has an           Fairness and abuse
                          independent quota       containment

  Per-plan                BASIC 100/s, PREMIUM    Commercial
                          500/s, ENTERPRISE       differentiation
                          1,000/s per user        

  Per-IP                  Login / registration    Protects anonymous
                          requests per source IP  endpoints

  Per-API                 Payments 10/s/user;     Protects expensive or
                          orders 100/s/user       sensitive APIs

  Per-tenant              A tenant-wide quota     Noisy-neighbor
                                                  isolation

  Per-service             A downstream            Protects one
                          service-specific quota  microservice or
                                                  dependency
  -----------------------------------------------------------------------

**Important:** the plan numbers above are example policy values. The
effective rate depends on the configured algorithm, capacity/refill or
window parameters, and the policy currently loaded by the gateway.

## 2.2 Why all dimensions are needed

-   A global quota limits total platform consumption but does not
    distribute that quota fairly.
-   A per-user quota prevents one authenticated user from exhausting
    another user's allocation, but many users together can still
    overload the platform.
-   A plan quota expresses a customer's purchased service tier.
-   An IP quota protects endpoints such as login where a user ID is not
    yet available.
-   An API quota allows strict protection for sensitive operations such
    as payments.
-   Tenant and service quotas isolate customers and downstream
    components.

The gateway resolves all matching rules and evaluates them as one
admission decision wherever the selected implementation supports atomic
batching.

------------------------------------------------------------------------

# 3. The Four C's --- C4 architecture model

The C4 model describes a software system at four zoom levels: **Context,
Container, Component and Code**. These are complementary views of the
same system, not four separate deployments.

## 3.1 Level 1 --- System Context

### Purpose

Show RateGuard as one system and explain who uses it and which external
systems it interacts with.

``` mermaid
flowchart LR
    Client[API Consumer / Browser]
    Admin[Platform Administrator]
    RG[RateGuard Platform]
    IdP[JWT / JWKS identity capability]
    Redis[(Redis)]
    DB[(PostgreSQL)]
    Kafka[(Kafka)]
    Obs[Prometheus / Grafana]

    Client -->|HTTPS + access token| RG
    Admin -->|Manage policies and view usage| RG
    RG <-->|Atomic rate-limit state| Redis
    RG <-->|Persist users, policies, orders, payments| DB
    RG <-->|Policy updates and telemetry events| Kafka
    RG -->|Metrics| Obs
    RG -->|Verify token using public key / JWKS| IdP
```

### Actors

  -----------------------------------------------------------------------
  Actor                   Goal                    Interaction
  ----------------------- ----------------------- -----------------------
  API consumer            Register, authenticate  Calls gateway endpoints
                          and call APIs           with or without JWT
                                                  depending on route

  Platform administrator  Manage quotas, plans    Uses admin APIs and
                          and inspect usage       React dashboard

  Operations engineer     Detect overload and     Uses Prometheus,
                          dependency failures     Grafana and logs

  Downstream microservice Execute business        Receives only
                          operation               gateway-approved
                                                  requests

  Infrastructure services Provide shared state,   Redis, PostgreSQL and
                          persistence and         Kafka
                          messaging               
  -----------------------------------------------------------------------

### System boundary

RateGuard includes the gateway, business services, configuration
service, monitoring service, shared contracts, dashboard and deployment
assets. Redis, PostgreSQL, Kafka and the metrics stack are
infrastructure dependencies in the deployment.

## 3.2 Level 2 --- Container View

A **container** in C4 means a separately deployable application or data
store; it does not necessarily mean a Docker container.

``` mermaid
flowchart TB
    C[Client / React dashboard]
    G[api-gateway<br/>Spring Cloud Gateway]
    SEC[service-security<br/>shared security module]
    COMMON[common<br/>contracts + Lua resources]
    U[user-service]
    CFG[rate-limit-config-service]
    O[order-service]
    P[payment-service]
    M[monitoring-service]
    D[dashboard<br/>React + Nginx]
    R[(Redis 7)]
    DB[(PostgreSQL<br/>service schemas)]
    K[(Kafka)]
    PR[Prometheus]
    GR[Grafana]

    C --> G
    C --> D
    D -->|/gw proxy| G
    G --> R
    G --> U
    G --> O
    G --> P
    G --> CFG
    G --> M
    U --> DB
    O --> DB
    P --> DB
    CFG --> DB
    CFG --> K
    K --> G
    G --> K
    K --> M
    M --> K
    G --> PR
    PR --> GR
    G -.uses.-> COMMON
    U -.uses.-> SEC
    O -.uses.-> SEC
    P -.uses.-> SEC
    CFG -.uses.-> SEC
    M -.uses.-> SEC
```

### Container responsibilities

-   **api-gateway:** public entry point, security boundary, route
    selection, policy resolution and rate-limit enforcement.
-   **common:** framework-light contracts, rule/key/event models and
    Redis Lua script resources shared by relevant modules.
-   **service-security:** reusable servlet-service resource-server
    configuration and authorization behavior.
-   **user-service:** registration, login, plan assignment, JWT issuing
    and public JWKS.
-   **rate-limit-config-service:** policy and plan CRUD, persistence,
    versioning and policy-change announcements.
-   **order-service:** representative high-volume business API.
-   **payment-service:** payment simulation with idempotency and
    stricter rate limits.
-   **monitoring-service:** asynchronous event consumer, rolling
    statistics, abuse detection, alerts and statistics APIs.
-   **dashboard:** administrator-facing React console.
-   **Redis:** distributed limiter state and atomic decision execution.
-   **PostgreSQL:** durable service data and policy configuration.
-   **Kafka:** asynchronous policy notifications and telemetry/alert
    event transport.
-   **Prometheus/Grafana:** metrics collection, alerting and
    visualization.

## 3.3 Level 3 --- Component View

The gateway is the critical runtime path. Its logical components have
the following responsibilities:

``` mermaid
flowchart TB
    Request[Incoming request]
    Auth[Spring Security JWT validation]
    Identity[IdentityHeadersFilter]
    Resolver[PolicyResolver]
    Cache[Policy cache / version]
    Filter[RateLimitGlobalFilter]
    Guard[GuardedRateLimiter]
    Multi[multi_policy.lua]
    Scripts[Algorithm Lua scripts]
    Redis[(Redis)]
    Headers[Rate-limit response headers]
    Router[Gateway route]
    Backend[Target microservice]
    Reject[429 / 503 JSON]

    Request --> Auth --> Identity --> Filter
    Filter --> Resolver
    Resolver <--> Cache
    Resolver --> Guard
    Guard --> Multi
    Multi --> Scripts
    Scripts <--> Redis
    Guard -->|Allowed| Headers --> Router --> Backend
    Guard -->|Rejected| Reject
```

### Main gateway components

1.  **Authentication / JWT resource server** validates signature, issuer
    and expiry.
2.  **IdentityHeadersFilter** removes untrusted identity headers
    supplied by a client and recreates trusted identity metadata from
    the verified token.
3.  **PolicyResolver** identifies all active policies matching the
    request dimensions.
4.  **Policy cache** serves a validated, versioned policy snapshot and
    avoids a configuration-service lookup on every request.
5.  **RateLimitGlobalFilter** orchestrates policy resolution, decision
    handling, response headers and routing.
6.  **GuardedRateLimiter** wraps Redis execution with timeout, bulkhead,
    circuit breaker and fallback policy.
7.  **RateLimiter implementations** represent algorithm strategies and
    use the corresponding Lua logic.
8.  **Redis Lua scripts** perform atomic state transitions and return an
    admission decision plus metadata.
9.  **Kafka event publisher** emits aggregated telemetry without
    blocking the API request path.
10. **Metrics instrumentation** records request outcomes, latency, Redis
    failures and degraded decisions.

## 3.4 Level 4 --- Code View

At code level, inspect the implementation in the repository rather than
relying only on diagrams:

-   `common`: rate-limiter contract, policy/rule DTOs, decision/event
    contracts, Redis key builder and Lua script resources.
-   `api-gateway`: policy resolver, gateway filter, guarded limiter,
    concrete algorithm implementations, JWT/security filters, Kafka
    event sink and metrics.
-   `rate-limit-config-service`: REST controllers, application services,
    persistence entities/repositories, policy versioning and Kafka
    publisher.
-   `user-service`: authentication endpoints, password handling, JWT
    signing and JWKS endpoint.
-   `order-service` / `payment-service`: controllers, domain/service
    logic, persistence and ownership/idempotency behavior.
-   `monitoring-service`: Kafka listeners, statistics aggregation, abuse
    detector and admin statistics APIs.
-   `service-security`: shared servlet security configuration.
-   `dashboard/src`: React views, API client, state and chart/policy
    administration components.

The repository's documented design uses a `RateLimiter` contract so the
gateway can select an algorithm without hard-coding each algorithm's
internal Redis state model. The Redis scripts own the critical atomic
state transition.

------------------------------------------------------------------------

# 4. High-Level Design (HLD)

## 4.1 HLD goals

1.  Enforce quotas before requests reach business services.
2.  Keep rate-limit state shared across gateway replicas.
3.  Preserve fairness across users and tenants.
4.  Support several rate-limit algorithms for different traffic
    profiles.
5.  Change policies without restarting the gateway.
6.  Keep telemetry and alert processing asynchronous.
7.  Degrade explicitly when Redis or Kafka is unhealthy.
8.  Make the design observable and testable.

## 4.2 Main request path

``` mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant G as API Gateway
    participant S as Spring Security
    participant I as Identity Filter
    participant P as Policy Resolver
    participant L as Guarded RateLimiter
    participant R as Redis
    participant B as Backend Service
    participant K as Kafka

    C->>G: HTTPS request + optional JWT
    G->>S: Authenticate / validate token
    S-->>G: Verified principal or anonymous route context
    G->>I: Establish trusted identity
    I->>I: Strip spoofed identity headers
    I->>P: Resolve matching policies
    P-->>G: Policy set + version
    G->>L: Evaluate policies
    L->>R: Atomic Lua decision (Redis TIME)
    R-->>L: Allowed / rejected + quota metadata
    alt Allowed
        L-->>G: Allowed + remaining/reset metadata
        G->>B: Forward request
        B-->>G: Business response
        G-->>C: Response + rate-limit headers
    else Rejected
        L-->>G: Rejected + retry/reset metadata
        G-->>C: HTTP 429 JSON
    end
    G-->>K: Aggregated telemetry asynchronously
```

## 4.3 Why enforcement belongs at the gateway

-   One enforcement point protects multiple backend services
    consistently.
-   Rejected traffic does not consume downstream application threads,
    database connections or payment capacity.
-   Authentication and trusted identity resolution happen before
    user-scoped policies are applied.
-   API path, tenant, user, IP and service context are available at the
    edge.
-   Backend services can focus on business behavior.

Gateway enforcement does not eliminate the need for service-level
protection for expensive internal operations or direct
service-to-service entry points. Any path that bypasses the gateway must
have its own access controls.

## 4.4 Shared state and horizontal scaling

If each gateway kept a local counter, four gateway instances each
allowing 100 requests could collectively allow roughly 400 requests.
RateGuard stores algorithm state in Redis and executes the decision in
Redis Lua, so gateway replicas coordinate through shared state.

Redis `TIME` is used inside the scripts so the rate-limit decision is
not dependent on each gateway host's wall clock.

## 4.5 Policy composition

For an authenticated request, a policy set might include:

-   Global platform policy.
-   Tenant policy.
-   Subscription-plan policy.
-   Per-user policy.
-   Per-API policy.
-   Per-service policy.

For anonymous login traffic, an IP policy can apply without a user
identity.

The request is admitted only when every applicable policy passes. The
multi-policy Lua script performs a read/check phase first and only
commits state if all included policies pass. This prevents a rejected
request from consuming a token in one policy while failing another
policy.

**Implementation caveat:** the queueing Leaky Bucket has a delay result
and is evaluated separately from the atomic batch. It can therefore
consume quota in the batch and subsequently be rejected by the queue.
The current combined atomic batch also requires all keys to be on one
Redis node; different Redis Cluster hash slots cause `CROSSSLOT`.

------------------------------------------------------------------------

# 5. Low-Level Design (LLD)

## 5.1 Request identity model

The gateway uses the verified security principal as the source of
authenticated identity:

  -----------------------------------------------------------------------
  Attribute               Source                  Usage
  ----------------------- ----------------------- -----------------------
  `sub` / user ID         Verified JWT            Per-user and customer
                                                  identity

  `tenant`                Verified JWT            Tenant isolation

  `plan`                  Verified JWT            Subscription plan
                                                  policy matching

  `roles`                 Verified JWT            Authorization

  Client IP               Gateway request plus    Anonymous / IP policy
                          trusted-proxy           
                          configuration           

  API identifier          Gateway route/path      API-specific policy
                          mapping                 

  Service identifier      Route destination /     Per-service policy
                          policy mapping          
  -----------------------------------------------------------------------

Client-supplied `X-User-Id`, `X-Tenant-Id`, `X-User-Plan` and
`X-User-Roles` are not trusted. The identity filter removes and replaces
these values using verified claims. IP forwarding headers must only be
trusted from configured proxy addresses.

## 5.2 Policy resolution

The resolver receives request context and returns the enabled rules that
match it.

Conceptual matching sequence:

1.  Determine whether the route is public or authenticated.
2.  Extract tenant, user and plan from verified identity where
    available.
3.  Determine the canonical API name and destination service.
4.  Resolve the caller IP using trusted-proxy rules.
5.  Load matching global, tenant, plan, customer, user, IP, API and
    service rules from the current policy snapshot.
6.  Validate and normalize the rules.
7.  If two matching rules resolve to the same Redis key, retain the
    stricter rule.
8.  Enforce the configured maximum of eight policies per request.
9.  Pass the policy set to the guarded limiter.

The exact policy fields and accepted scopes are documented in
[`docs/API.md`](docs/API.md).

## 5.3 RateLimiter abstraction

The common abstraction separates the admission contract from
algorithm-specific state. Each implementation must define:

-   How a policy is translated to algorithm parameters.
-   Which Redis key(s) identify its state.
-   Which Lua script performs the state transition.
-   How Redis return values map to an allow/reject/delay decision.
-   How remaining quota, reset time and retry delay are calculated.
-   What key TTL is appropriate for that algorithm.

This is important because token bucket state is not the same as
sliding-log state. Do not force all algorithms into one generic counter.

## 5.4 Redis execution model

1.  Gateway selects the relevant script and arguments.
2.  Redis executes Lua atomically on the server.
3.  The script obtains current time using Redis `TIME`.
4.  It reads the existing state.
5.  It calculates whether the request is admissible.
6.  If admitted, it updates state and expiry.
7.  If rejected, it leaves the relevant state unchanged where the
    algorithm's semantics permit.
8.  It returns a structured decision to the gateway.

Atomic Lua execution prevents two concurrent gateway instances from both
reading the same old counter and independently admitting requests beyond
the limit.

## 5.5 Multi-policy atomic check

For ordinary batched policies, `multi_policy.lua` follows a
check-then-commit design:

``` mermaid
flowchart TD
    Start[Receive policy set]
    Read[Read all policy states]
    Evaluate[Evaluate every policy]
    Pass{All policies pass?}
    Commit[Commit all state updates]
    Reject[Reject without committing any batched policy]
    Result[Return combined decision and limiting policy]
    Start --> Read --> Evaluate --> Pass
    Pass -->|Yes| Commit --> Result
    Pass -->|No| Reject --> Result
```

This avoids quota leakage across policies. For example, if a user's
token bucket passes but the global policy rejects, the user token is not
consumed by the failed request.

The queueing Leaky Bucket is the documented exception because its
delay/queue admission semantics are handled separately.

## 5.6 Key construction

Documented key convention:

``` text
rg:{<tenant>:<scope>:<subject>}:<api>:<algo>
```

Examples:

``` text
rg:{acme:user:6f1c...}:orders:tb
rg:{acme:user:6f1c...}:payments:swl
rg:{public:ip:203.0.113.9}:auth:swc
rg:{acme:global:app}:all:fw
```

-   The `{...}` segment is a Redis Cluster hash tag.
-   Key components are sanitized so user-controlled values cannot inject
    braces, separators or a different hash tag.
-   Each algorithm assigns a TTL based on its state semantics.
-   Fixed Window stores its current window start in the value, not in a
    changing key name.
-   Expired state is equivalent to an unused limiter state; no periodic
    cleanup job is required.

The hash-tag convention places all state for a subject into one slot,
but a multi-policy request spanning different subjects (for example,
user and global keys) can still span slots. The current multi-policy
atomic script therefore has a Redis Cluster limitation described later.

------------------------------------------------------------------------

# 6. Component specifications --- six required dimensions

The six dimensions below are applied consistently to every deployable
component:

1.  Primary Purpose & Key Responsibilities
2.  Measuring Success (KPIs)
3.  Data Flow, Response Times & Failure Impact
4.  Technologies, Advantages & Limitations
5.  Scalability & Performance Targets
6.  Security, Reliability & Compliance

**KPI note:** numerical values below are proposed initial SLOs /
engineering targets for capacity planning and load testing, not measured
results from this repository. Establish final thresholds only after
benchmarking on the target hardware and deployment topology.

## 6.1 `api-gateway`

### 1. Primary Purpose & Key Responsibilities

-   Single public entry point for client API traffic.
-   Validates JWTs for protected routes.
-   Applies route-level authorization.
-   Removes spoofable identity headers and propagates verified identity.
-   Resolves all applicable rate-limit policies.
-   Executes rate-limit decisions through Redis-backed Lua scripts.
-   Routes admitted requests to user, order, payment, configuration and
    monitoring services.
-   Returns consistent `429`, `503`, `504`, `401` and `403` responses.
-   Adds rate-limit and correlation headers.
-   Publishes aggregated traffic events asynchronously.
-   Exposes Micrometer/Actuator metrics.
-   Protects Redis calls with timeout, bulkhead and circuit breaker.

### 2. Measuring Success (KPIs)

  -----------------------------------------------------------------------
  KPI                                 Proposed target / interpretation
  ----------------------------------- -----------------------------------
  Gateway availability                99.9% or higher initial objective

  Rate-limit decision latency         P95 under 10 ms; validate under
                                      representative Redis load

  Gateway overhead                    Keep limiter/auth overhead within a
                                      measured latency budget

  Correct enforcement                 No over-admission for exact
                                      algorithms in concurrency tests

  Rejected request correctness        Every quota rejection returns the
                                      documented 429 contract

  Policy freshness                    Change visible within seconds;
                                      current design uses Kafka plus
                                      5-second polling

  Redis degraded detection            Circuit/fallback metrics and alert
                                      emitted

  Error rate                          Separate gateway failures from
                                      intentional 429 decisions
  -----------------------------------------------------------------------

### 3. Data Flow, Response Times & Failure Impact

**Flow:** request → JWT validation → trusted identity → policy
resolution → guarded limiter → Redis Lua → route or reject.

The gateway performs one Redis round trip for the atomic multi-policy
decision on the standard path. Actual response time depends on Redis
network distance, script cost, policy count, gateway load and connection
saturation; do not treat a target as a measured result.

Failure impact: - Redis unavailable: apply the configured per-API
fail-open or fail-closed mode. - Policy service unavailable: keep last
valid snapshot or built-in defaults; report policy-load failure. - Kafka
unavailable: telemetry is dropped/countable and does not block the
request. - Downstream unavailable: return gateway `503` or timeout
`504`; rate limiting is still enforced first. - Gateway instance
failure: load balancer routes to another replica; shared Redis state
preserves quotas.

### 4. Technologies, Advantages & Limitations

**Technologies:** Java 21, Spring Boot, Spring Cloud Gateway/WebFlux,
Spring Security resource server, Redis/Lettuce, Resilience4j,
Micrometer, Kafka.

**Advantages:** centralized policy enforcement, low backend waste,
reactive request routing, shared distributed state, consistent security
and response handling.

**Limitations:** gateway is a critical dependency and must be highly
available; policy resolution and Redis add latency; the current atomic
multi-policy approach is not compatible with keys spread across Redis
Cluster slots; a queueing bucket adds request delay and gateway resource
occupancy.

### 5. Scalability & Performance Targets

-   Scale gateway horizontally behind a load balancer.
-   Keep the gateway stateless with respect to limiter counters.
-   Use Redis as shared state.
-   Keep policy snapshots cached and versioned.
-   Keep Kafka publishing asynchronous and bounded.
-   Load-test 100 and 1,000 concurrent users and a 10,000
    requests/second target profile; report measured results separately.
-   Monitor CPU, event-loop saturation, active connections, Redis
    latency and P95/P99 gateway latency.

### 6. Security, Reliability & Compliance

-   JWT RS256 signature, issuer and expiry validation.
-   Trust identity only from verified claims.
-   Strip client-supplied identity headers.
-   Restrict admin routes with role-based access.
-   Use trusted proxy configuration for client IP resolution.
-   Avoid logging tokens, raw IPs or email addresses.
-   Apply Redis timeout, bulkhead and circuit breaker.
-   Use per-API fail-open/fail-closed decisions; payments default to
    fail-closed in the documented configuration.
-   Correlation IDs support traceability.

## 6.2 `common`

### 1. Primary Purpose & Key Responsibilities

-   Holds framework-light contracts shared across modules.
-   Defines the `RateLimiter` contract and rate-limit rule/decision
    types.
-   Holds policy DTOs and event envelopes.
-   Builds sanitized Redis keys through `RedisKeyBuilder`.
-   Packages Lua scripts used by the gateway.
-   Provides common validation and serialization contracts where
    applicable.

### 2. Measuring Success (KPIs)

-   No duplicated rate-limit contract definitions across modules.
-   Stable backward-compatible DTOs.
-   Rule validation catches invalid algorithm parameters before Redis
    execution.
-   Key builder produces deterministic, sanitized keys.
-   Lua script resources are packaged and discoverable.
-   No dependency on gateway-only or service-specific application
    layers.

### 3. Data Flow, Response Times & Failure Impact

`common` is a compile-time library, not a network service. Gateway code
consumes its contracts, key builder, policy types and script resources.
It has no independent request response time.

A defect in a shared contract or key builder can affect every consumer,
so compatibility and tests are critical. A malformed key can split a
user's quota or create unsafe key collisions; a broken script resource
can make enforcement fail.

### 4. Technologies, Advantages & Limitations

**Technologies:** Java 21, Maven module, Redis Lua resources,
serialization/validation types.

**Advantages:** consistent contracts, reduced duplication, shared tests
and framework-light reuse.

**Limitations:** avoid turning this module into a shared business-logic
monolith; changes require coordinated consumer compatibility; it is not
a place for service-specific persistence or orchestration.

### 5. Scalability & Performance Targets

-   Keep DTOs immutable where practical.
-   Keep key construction deterministic and low-allocation.
-   Keep policy validation inexpensive.
-   No runtime scaling requirement; its performance affects each gateway
    request path.
-   Add contract tests whenever a shared model or script interface
    changes.

### 6. Security, Reliability & Compliance

-   Sanitize tenant, user, API and scope fragments before key
    construction.
-   Do not include secrets or raw sensitive values in events/DTOs.
-   Validate numeric limits, time units and algorithm-specific
    parameters.
-   Version shared contracts carefully.
-   Unit-test key sanitization, validation and serialization.

## 6.3 `service-security`

### 1. Primary Purpose & Key Responsibilities

-   Provides shared servlet-based resource-server security configuration
    for backend services.
-   Applies JWT authentication and role checks consistently.
-   Protects `/admin/**` and `/internal/**` endpoints.
-   Standardizes JSON `401` and `403` responses.
-   Reduces security configuration drift between servlet microservices.

### 2. Measuring Success (KPIs)

-   Protected endpoints reject invalid or expired tokens.
-   Non-admin users cannot invoke admin operations.
-   Internal endpoints reject requests without the expected internal
    credential.
-   All servlet services return a consistent error contract.
-   Security regression tests pass in each consuming service.

### 3. Data Flow, Response Times & Failure Impact

A backend request arrives with gateway-forwarded bearer identity
context/token as configured. The service security filter chain validates
the token and applies authorization before controller execution.

A security configuration defect can expose administrative or internal
operations. The module is local to each consuming service process; it
does not make a network call for every authorization decision if JWT
validation uses locally cached public-key material.

### 4. Technologies, Advantages & Limitations

**Technologies:** Spring Security, OAuth2 Resource Server/JWT support,
shared Maven module.

**Advantages:** reusable policy, consistent authorization, less
boilerplate.

**Limitations:** servlet security configuration is not automatically
interchangeable with the reactive gateway security chain;
public-key/JWKS caching and rotation behavior must be considered; a
shared module can create coordinated upgrade requirements.

### 5. Scalability & Performance Targets

-   Stateless JWT validation supports horizontal scaling.
-   Avoid synchronous JWKS fetch on every request; rely on framework key
    caching.
-   Keep authorization rules deterministic.
-   Target negligible local authorization overhead relative to the
    service's total request budget; measure in load tests.

### 6. Security, Reliability & Compliance

-   Enforce least privilege and role checks.
-   Keep internal shared credentials in a secret manager in production.
-   Avoid returning token validation details to clients.
-   Rotate signing keys with a planned overlap strategy; overlapping key
    rotation is not currently implemented.
-   Audit administrative policy and plan changes.

## 6.4 `user-service`

### 1. Primary Purpose & Key Responsibilities

-   Registers users and authenticates credentials.
-   Issues RS256-signed short-lived access tokens.
-   Publishes public signing-key metadata through JWKS.
-   Assigns the default BASIC plan during registration.
-   Allows authorized administrators to change a user's plan.
-   Supplies verified identity claims consumed by the gateway.

### 2. Measuring Success (KPIs)

-   Login and registration success/error rates.
-   Authentication latency P95/P99.
-   JWT validation success and failure counts.
-   JWKS availability and cache refresh success.
-   Password-hashing CPU and latency.
-   Account abuse and login rate-limit rejection counts.

### 3. Data Flow, Response Times & Failure Impact

Registration → validate request → create BASIC USER → persist user.\
Login → verify password hash → issue access token → return token and
expiry.\
Gateway → obtain JWKS public key → validate access token locally.

If user-service is unavailable, new registrations and logins fail, but
already-issued unexpired JWTs can continue to be validated using
cached/public key material. A signing-key/JWKS problem can prevent
authentication for new or uncached key IDs.

### 4. Technologies, Advantages & Limitations

**Technologies:** Spring Boot, Spring Security, RS256 JWT, JWKS,
PostgreSQL and service-security.

**Advantages:** asymmetric signing means the gateway needs only the
public key; identity and plan claims are available without a per-request
user-service lookup.

**Limitations:** token claims remain valid until expiry unless
revocation/introspection is added; access tokens have a documented
15-minute lifetime; overlapping JWT key rotation is not implemented;
plan changes are reflected in newly issued tokens unless a separate
policy lookup/refresh mechanism updates existing identity context.

### 5. Scalability & Performance Targets

-   Scale stateless service replicas horizontally.
-   Use database indexes for login identity lookups.
-   Protect login and registration with IP-based rate limiting at the
    gateway.
-   Keep password hashing intentionally expensive but tune it against
    CPU and latency budgets.
-   Target authentication P95 under an agreed product SLO after
    measuring on deployment hardware.

### 6. Security, Reliability & Compliance

-   Passwords must be stored as salted adaptive hashes, never plaintext.
-   Registration cannot self-select tenant, role or subscription plan.
-   Admin-only plan changes.
-   RS256 private key stays in a secret store; public key is published
    through JWKS.
-   Generic invalid-credential/token errors avoid account/token detail
    leakage.
-   Rate-limit anonymous login and registration endpoints.
-   Protect user PII and avoid putting email/password/token values into
    logs or events.

## 6.5 `rate-limit-config-service`

### 1. Primary Purpose & Key Responsibilities

-   Creates, reads, updates and deletes rate-limit policies.
-   Manages subscription plan catalogue.
-   Validates scope, algorithm and parameter combinations.
-   Persists configuration in PostgreSQL.
-   Increments a monotonic policy version.
-   Exposes a protected internal policy snapshot endpoint.
-   Publishes policy-update notifications after database commit.

### 2. Measuring Success (KPIs)

-   Policy CRUD success/error rates.
-   Policy validation rejection count.
-   Policy propagation delay to gateway replicas.
-   Snapshot endpoint latency and availability.
-   Version monotonicity (no rollback from delayed messages).
-   Percentage of gateway replicas on the latest policy version.

### 3. Data Flow, Response Times & Failure Impact

Admin request → gateway authentication/authorization → config service →
validate policy → database transaction and version update → commit →
Kafka notification. Gateways consume the update and refresh their local
snapshot. A five-second version poll is the safety net if a Kafka
notification is missed.

If the config service is unavailable, gateways continue with the last
good snapshot or built-in defaults. A bad snapshot is rejected as a
whole; the previous valid snapshot remains active.

### 4. Technologies, Advantages & Limitations

**Technologies:** Spring Boot, PostgreSQL, Spring Data/JDBC as
implemented, Kafka producer, REST APIs and service-security.

**Advantages:** centralized policy governance, durable configuration,
versioned updates, no gateway restart.

**Limitations:** policy propagation is eventually consistent over a
short interval; Kafka is notification rather than the durable source of
truth; config service availability affects policy changes but should not
block normal traffic; snapshot validation and schema evolution must be
handled carefully.

### 5. Scalability & Performance Targets

-   Scale read endpoints horizontally.
-   Keep write operations transactional and serialize version increments
    appropriately.
-   Cache policy snapshots in gateways.
-   Keep request-time policy lookup local; do not call config service
    synchronously for every API request.
-   Target policy propagation within a few seconds under normal
    conditions; measure end-to-end delay.

### 6. Security, Reliability & Compliance

-   Admin-only CRUD and plan changes.
-   Internal snapshot endpoint protected by a shared internal token.
-   Never route internal endpoints to public clients.
-   Validate limits and algorithm parameters.
-   Record who changed a policy and when.
-   Store secrets outside source control.
-   Keep the last known-good policy snapshot if a refresh is invalid or
    unavailable.

## 6.6 `order-service`

### 1. Primary Purpose & Key Responsibilities

-   Provides a representative high-volume business API.
-   Creates and retrieves orders.
-   Enforces owner-scoped data access.
-   Demonstrates the effect of user, plan, API, tenant and global
    quotas.
-   Persists order data in its service schema.

### 2. Measuring Success (KPIs)

-   Order create/read success rates.
-   P95/P99 endpoint latency.
-   Database query latency and connection-pool utilization.
-   Number of requests rejected at gateway.
-   Unauthorized cross-user order access attempts.
-   Error rate and downstream dependency health.

### 3. Data Flow, Response Times & Failure Impact

Client → gateway JWT/rate checks → order-service → ownership validation
→ database operation → response. The order service is not invoked for a
request rejected at the gateway.

If order-service or its database is unavailable, the gateway returns a
downstream failure response (documented behavior: 503; timeout may
become 504). The rate-limit decision still occurs before routing.

### 4. Technologies, Advantages & Limitations

**Technologies:** Spring Boot, Spring Security/service-security,
PostgreSQL and REST.

**Advantages:** clear example of a high-volume API and service-owned
data.

**Limitations:** it is a reference business service, not a complete
order-management domain; rate limiting does not replace database
constraints, idempotency, business validation or authorization.

### 5. Scalability & Performance Targets

-   Scale stateless application replicas horizontally.
-   Tune JDBC pool, indexes and query pagination.
-   Cap page size (documented API caps page size at 100).
-   Keep DB connection usage within the database's capacity.
-   Set P95/P99 targets after load testing; use gateway rejection and
    service saturation metrics together.

### 6. Security, Reliability & Compliance

-   Validate JWT and authorization in the service as defense in depth.
-   Restrict order reads to the owner; foreign order IDs return
    not-found behavior.
-   Validate amount/currency and request payloads.
-   Avoid logging sensitive customer data.
-   Use database migrations and backups.
-   Ensure internal service ports are not exposed directly in the demo
    deployment.

## 6.7 `payment-service`

### 1. Primary Purpose & Key Responsibilities

-   Simulates payment creation and retrieval.
-   Demonstrates stricter per-API rate limiting.
-   Requires an `Idempotency-Key` for payment creation.
-   Returns the original result for replay of the same idempotency key.
-   Enforces owner-scoped payment retrieval.
-   Demonstrates protection of sensitive downstream operations.

### 2. Measuring Success (KPIs)

-   Payment simulation success/decline/error rates.
-   Duplicate request replay correctness.
-   Idempotency-key conflict count.
-   Payment API 429 rate.
-   P95/P99 payment latency.
-   Database and downstream dependency health.

### 3. Data Flow, Response Times & Failure Impact

Client → gateway authentication → strict payment quota (example 10
requests/second/user) → payment-service → idempotency lookup → simulate
payment → persist result → response.

Redis unavailable: configured payment policy is fail-closed and returns
503 rather than allowing an unthrottled burst. Payment service is a
simulation; it does not move real money.

### 4. Technologies, Advantages & Limitations

**Technologies:** Spring Boot, PostgreSQL, service-security, idempotency
key handling and gateway rate limiting.

**Advantages:** demonstrates stricter protection for high-risk
operations and safe retries.

**Limitations:** payment processor integration, settlement,
reconciliation, fraud engine and real financial ledger are outside the
project scope; idempotency behavior must be made durable and
transactionally correct for a production payment platform.

### 5. Scalability & Performance Targets

-   Scale application replicas horizontally.
-   Keep payment writes idempotent under concurrency.
-   Protect database and external processor capacity with strict quotas.
-   Tune DB connection pool and transaction duration.
-   Use conservative P95/P99 targets and load-test the full idempotency
    path.

### 6. Security, Reliability & Compliance

-   Fail closed when the limiter is unavailable for the payment API.
-   Require authentication and authorization.
-   Require and validate `Idempotency-Key`.
-   Never log cardholder data, secrets or access tokens.
-   Use TLS, secret management, audit trails and least privilege in
    production.
-   The project is a payment simulation, not a PCI-compliant payment
    processing system.

## 6.8 `monitoring-service`

### 1. Primary Purpose & Key Responsibilities

-   Consumes gateway traffic summaries and rate-limit events from Kafka.
-   Aggregates request and rejection statistics.
-   Tracks active users and API/plan/algorithm breakdowns.
-   Detects suspicious traffic and repeated abuse patterns.
-   Publishes alert events.
-   Exposes admin statistics APIs for the dashboard.

### 2. Measuring Success (KPIs)

-   Kafka consumer lag.
-   Event processing throughput.
-   Event processing failure count.
-   Statistics freshness.
-   Alert detection latency.
-   Dropped/duplicate event handling.
-   API latency for statistics endpoints.

### 3. Data Flow, Response Times & Failure Impact

Gateway aggregates telemetry → Kafka traffic topic → monitoring consumer
→ rolling statistics / abuse detector → alert topic and statistics API →
React dashboard.

Telemetry is best-effort and does not block the request path. If Kafka
is down, gateway events are dropped and counted. If monitoring-service
is down, Kafka retains events according to topic retention and consumer
recovery behavior.

### 4. Technologies, Advantages & Limitations

**Technologies:** Spring Boot, Kafka consumers/producers, in-memory
rolling statistics, REST, Micrometer.

**Advantages:** decouples analytics from request processing; enables
abuse detection and operational visibility.

**Limitations:** documented rolling statistics are in memory per
instance. Run one monitoring-service instance or move the aggregation
state to a shared store before horizontally scaling it. Event telemetry
is aggregated/best-effort, not a financial audit ledger.

### 5. Scalability & Performance Targets

-   Monitor consumer lag and processing rate.
-   Partition topics by a key that supports the required
    ordering/aggregation.
-   For multi-instance scaling, externalize rolling state to Redis or a
    durable analytics store.
-   Bound event queues and batch processing.
-   Set a statistics freshness objective (for example, dashboard data
    under 10 seconds old) and validate with load tests.

### 6. Security, Reliability & Compliance

-   Restrict statistics and alert APIs to administrators.
-   Avoid raw IP, email, JWT and sensitive payload fields in events.
-   Hash user identifiers for analytics where identity is not required.
-   Bound metric labels and event dimensions.
-   Configure Kafka ACLs, TLS and replication in production.
-   Treat telemetry as best-effort operational data, not the system of
    record.

## 6.9 `dashboard` (React console)

### 1. Primary Purpose & Key Responsibilities

-   Shows traffic totals, allowed/rejected requests and 429 percentage.
-   Displays active users, plan/algorithm/API breakdowns and top
    rejected APIs.
-   Displays Redis health and alerts.
-   Allows authorized administrators to create, edit, enable/disable and
    delete rate-limit policies.
-   Uses the gateway proxy path rather than exposing backend services
    directly.

### 2. Measuring Success (KPIs)

-   Dashboard page load time.
-   Statistics freshness.
-   Admin action success/failure rate.
-   Policy update propagation time.
-   Browser JavaScript error rate.
-   Accessibility and usability checks.

### 3. Data Flow, Response Times & Failure Impact

React UI → Nginx `/gw/` proxy → API gateway → monitoring/config
services. Dashboard reads are subject to admin authorization. A
dashboard outage does not stop API enforcement; gateway policy cache and
Redis continue operating.

### 4. Technologies, Advantages & Limitations

**Technologies:** React, Vite, JavaScript/TypeScript as present in
source, charting/UI dependencies and Nginx.

**Advantages:** visual operational control plane; policy changes do not
require command-line access.

**Limitations:** it is an admin console, not an enforcement point; it
depends on gateway/config/monitoring APIs; dashboard statistics inherit
the monitoring service's in-memory scaling limitation.

### 5. Scalability & Performance Targets

-   Serve static assets through Nginx/CDN.
-   Paginate or bound large policy/event lists.
-   Cache read-only dashboard queries briefly where safe.
-   Keep chart refresh frequency reasonable.
-   Target fast initial render and dashboard refresh under a few seconds
    on the local stack; benchmark separately.

### 6. Security, Reliability & Compliance

-   Do not embed service secrets in the frontend.
-   Use authenticated admin sessions/tokens and server-side role checks.
-   Protect against XSS; avoid unsafe HTML rendering.
-   Keep CORS and proxy configuration restrictive.
-   Do not expose backend service ports publicly.
-   Do not rely on UI visibility as authorization; every admin API must
    enforce roles server-side.

## 6.10 Infrastructure dependencies

### Redis

**Purpose:** authoritative short-lived limiter state and atomic Lua
execution.\
**KPIs:** command latency, memory, CPU, rejected connections, evictions,
replication/failover health.\
**Failure:** gateway applies API-specific fallback.\
**Limitations:** asynchronous replication can lose recent counters
during failover; multi-policy script has Redis Cluster cross-slot
limitation; eviction can reset quotas.\
**Targets:** keep memory headroom, monitor latency and avoid eviction
policies that silently discard active limiter keys.\
**Security:** private network, ACL/authentication, TLS where supported,
secret management and restricted commands.

### PostgreSQL

**Purpose:** durable user, order, payment-simulation and policy data;
service schemas separate migration histories.\
**KPIs:** query latency, connection pool saturation, locks, slow
queries, replication/backup health.\
**Failure:** affected service operations fail; gateways can continue
using last known policy snapshot.\
**Limitations:** shared database infrastructure is not the same as
shared service ownership; schema-per-service is a practical demo
boundary, while independent databases are stronger isolation.\
**Security:** least-privilege service accounts, encrypted
transport/storage, backups and migrations.

### Kafka

**Purpose:** policy-update announcements, traffic summaries, quota
utilization and abuse alerts.\
**KPIs:** consumer lag, broker availability, publish failures, dropped
event counts, processing latency.\
**Failure:** telemetry remains best-effort; policy version polling
repairs missed notifications.\
**Limitations:** event delivery is not used as a synchronous request
dependency; duplicate/out-of-order events must be handled.\
**Security:** ACLs, TLS, replication factor 3 as a production
recommendation, topic retention and schema governance.

### Prometheus and Grafana

**Purpose:** metrics scraping, alert rules and dashboards.\
**KPIs:** scrape success, alert delivery, dashboard availability, metric
cardinality.\
**Failure:** business APIs continue; visibility is reduced.\
**Limitations:** metrics are not a replacement for logs/traces or
durable audit events.\
**Security:** restrict access, avoid public exposure and bound labels.

------------------------------------------------------------------------

# 7. Rate-limit scopes and policy composition

## 7.1 Global limit

**Purpose:** cap total platform consumption.

Example: 10,000 requests/second across all users and tenants.

-   Protects shared gateway, Redis, database and downstream capacity.
-   Alone, it is unfair: one user can consume the entire shared budget.
-   Implemented as a global policy key matched for every applicable
    request.
-   Must be combined with per-user/per-tenant controls.
-   A global key is a hot key under high traffic; benchmark it and plan
    capacity carefully.

## 7.2 Per-user limit

**Purpose:** fair usage and abuse containment.

Example: one user can issue up to 100 requests/second under a BASIC
policy.

-   Identity comes from the verified JWT subject, not a client-provided
    header.
-   Each user has a distinct Redis key.
-   The same user receives a shared quota across gateway replicas.
-   Multiple browser sessions for the same user share the same user
    quota.
-   Different users do not consume one another's per-user quota.

## 7.3 Per-plan limit

**Purpose:** enforce commercial subscription tiers.

  Plan           Example limit per user
  ------------ ------------------------
  BASIC             100 requests/second
  PREMIUM           500 requests/second
  ENTERPRISE      1,000 requests/second

-   Plan is obtained from verified identity claims in the current
    request flow.
-   Admins change a user's plan through protected administration.
-   Plan policy changes are distributed through the versioned policy
    mechanism.
-   Be aware that a plan claim embedded in an already-issued JWT can
    remain stale until a new token is issued, depending on the
    implementation's identity refresh strategy.

## 7.4 Per-IP limit

**Purpose:** protect anonymous endpoints before a user is authenticated.

Examples: login and registration.

-   Uses the client IP resolved by the gateway.
-   `X-Forwarded-For` must only be trusted from configured reverse
    proxies/load balancers.
-   Without trusted-proxy configuration, the gateway may see the load
    balancer address for all users.
-   IP limits can affect users behind a shared NAT; combine them with
    account/device signals where appropriate.
-   Do not use IP as the sole identity for authenticated users.

## 7.5 Per-API limit

**Purpose:** apply different protection to endpoints with different
risk/cost.

Examples:

-   Payments: 10 requests/second/user.
-   Orders: 100 requests/second/user.
-   Login: stricter IP-based limit.
-   Read-only endpoints: potentially higher quota than writes.

The gateway maps the incoming route to a canonical API identifier, then
resolves matching API rules. This prevents a general plan quota from
being the only protection for a sensitive operation.

## 7.6 Per-tenant and per-service limits

**Per-tenant:** creates an isolation boundary across users belonging to
the same tenant. One tenant cannot consume all shared capacity.

**Per-service:** protects a particular downstream service, for example
the payment service, independently of the overall platform quota.

The service identifier must be derived from trusted gateway route
configuration, not from an arbitrary client header.

## 7.7 Combined policy example

Assume a PREMIUM user from tenant `acme` calls `POST /api/payments`.

Applicable policies could be:

1.  Global platform: 10,000/s.
2.  Tenant `acme`: configured tenant quota.
3.  PREMIUM plan: 500/s/user.
4.  User-specific override: configured user quota if present.
5.  Payments API: 10/s/user.
6.  Payment service: configured service budget.

The request passes only if all applicable checks pass. The most
restrictive policy is reflected in response quota headers.

**Atomicity caveat:** the current non-queue batch performs all checks
and commits together. The queueing Leaky Bucket is evaluated separately
and can consume quota before its queue rejects. The batch also requires
a single Redis node for all keys; see [Production deployment
considerations](#20-production-deployment-considerations).

------------------------------------------------------------------------

# 8. Rate-limiting algorithms --- implementation and walkthroughs

RateGuard provides four algorithm families and six concrete modes:

1.  Token Bucket.
2.  Leaky Bucket meter.
3.  Leaky Bucket queue.
4.  Fixed Window.
5.  Sliding Window Log.
6.  Sliding Window Counter.

The implementations follow the `RateLimiter` abstraction and use Redis
Lua scripts for the state transition. Redis `TIME` is the time source
inside the scripts.

## 8.1 Algorithm comparison

  ----------------------------------------------------------------------------------------------------------
  Algorithm   Code                       Redis state per    Accuracy          Burst behavior Main trade-off
                                         key                                                 
  ----------- -------------------------- ------------------ ----------------- -------------- ---------------
  Token       `TOKEN_BUCKET` (`tb`)      Hash: `tokens`,    Exact relative to Allows up to   Needs capacity
  Bucket                                 `ts`               script            capacity, then and refill rate
                                                            time/parameters   refill rate    

  Leaky       `LEAKY_BUCKET` (`lb`)      Hash: `level`,     Exact             Tolerates      Admission
  Bucket                                 `ts`                                 backlog up to  behavior
  meter                                                                       capacity       mirrors token
                                                                                             bucket

  Leaky       `LEAKY_BUCKET_QUEUE`       String:            Exact scheduling  Smooths        Gateway holds
  Bucket      (`lbq`)                    `next free slot`   model             release at     request; queue
  queue                                                                       constant rate  full rejects

  Fixed       `FIXED_WINDOW` (`fw`)      Hash: `start`,     Exact per fixed   Can allow      Cheapest but
  Window                                 `count`            window            close to 2x    boundary spike
                                                                              around         
                                                                              boundary       

  Sliding     `SLIDING_WINDOW_LOG`       Sorted set, one    Exact rolling     No extra burst Memory O(limit)
  Window Log  (`swl`)                    member per         window            beyond limit   
                                         accepted request                                    

  Sliding     `SLIDING_WINDOW_COUNTER`   Hash: `start`,     Approximate       Removes        O(1) state,
  Window      (`swc`)                    `cur`, `prev`                        fixed-window   approximation
  Counter                                                                     boundary       error
                                                                              spike; may     
                                                                              over-admit     
  ----------------------------------------------------------------------------------------------------------

## 8.2 Token Bucket (`TOKEN_BUCKET` / `tb`)

### Concept

A bucket stores tokens. A request consumes one token. Tokens are
replenished continuously at a configured rate until the bucket reaches
its capacity.

Parameters: - `capacity`: maximum number of tokens. - `refillRate`:
tokens replenished per configured time unit. - `now`: Redis server
time. - `tokens`: current token balance. - `ts`: last update timestamp.

### Redis state

``` text
key: rg:{tenant:user:subject}:api:tb
type: HASH
fields:
  tokens = current token balance
  ts     = last refill timestamp
```

### Decision logic

``` text
elapsed = redisNow - lastTimestamp
refilled = min(capacity, tokens + elapsed * refillRate)
if refilled >= requestCost:
    tokensAfter = refilled - requestCost
    ALLOW
else:
    retryAfter = (requestCost - refilled) / refillRate
    REJECT
persist tokensAfter and redisNow
set TTL based on time needed to refill / policy semantics
```

The actual Lua script is the authoritative implementation; the
pseudocode explains the algorithm.

### Example

Capacity = 100 tokens; refill = 10 tokens/second.

-   At full capacity, a burst of 100 requests can be admitted.
-   If 100 tokens are consumed, another request must wait for
    replenishment.
-   After one second, approximately 10 tokens are available again.
-   Sustained traffic is bounded by the refill rate.

### How to trace it in the project

1.  Find the `TOKEN_BUCKET` algorithm enum/code.
2.  Find the class implementing the `RateLimiter` contract for token
    bucket.
3.  Follow the script resource loaded by that implementation.
4.  Inspect the Redis key built with suffix `tb`.
5.  Inspect the Lua fields `tokens` and `ts`.
6.  Inspect the script arguments for capacity/refill rate/cost.
7.  Inspect the return mapping to allowed/rejected and retry metadata.
8.  Run the token-bucket Lua suite and the gateway rate-limit tests.
9.  Compare behavior with the token-bucket row in
    `docs/ALGORITHM_COMPARISON.md`.

### Best use

Default for user plan limits where short bursts are acceptable but
sustained rate must be controlled.

## 8.3 Leaky Bucket --- meter (`LEAKY_BUCKET` / `lb`)

### Concept

The meter treats requests as adding water to a bucket. The bucket drains
at a constant rate. If adding the next request would exceed capacity,
the request is rejected.

Parameters: - `capacity`: maximum backlog/level. - `leakRate`: amount
drained per second. - `level`: current bucket level. - `ts`: last update
time.

### Redis state

``` text
key: rg:{tenant:scope:subject}:api:lb
type: HASH
fields:
  level = current accumulated level
  ts    = last update timestamp
```

### Decision logic

``` text
elapsed = redisNow - lastTimestamp
drained = max(0, level - elapsed * leakRate)
if drained + requestCost <= capacity:
    levelAfter = drained + requestCost
    ALLOW
else:
    REJECT
persist levelAfter and redisNow
```

### Relationship to Token Bucket

For equivalent capacity and rate parameters, the meter has the same
admission envelope as a token bucket, expressed as accumulated backlog
rather than available tokens. It does not itself queue and delay a
request; it accepts or rejects.

### How to trace it

1.  Find `LEAKY_BUCKET` and the meter implementation.
2.  Follow the script resource and `lb` key suffix.
3.  Inspect `level` and `ts`.
4.  Trace how `leakRate` is normalized from the policy time unit.
5.  Inspect the returned remaining capacity/retry metadata.
6.  Run the Leaky Bucket meter Lua tests and concurrency tests.

### Best use

Useful when the business language is naturally expressed as
backlog/drain capacity, or when comparing token-bucket and leaky-meter
admission behavior.

## 8.4 Leaky Bucket --- queue (`LEAKY_BUCKET_QUEUE` / `lbq`)

### Concept

Unlike the meter, the queueing variant schedules requests for future
execution at a constant spacing. It smooths a burst rather than simply
admitting a burst.

The implementation uses a virtual queue represented by the next free
slot.

### Redis state

``` text
key: rg:{tenant:scope:subject}:api:lbq
type: STRING
value: next free slot timestamp
```

### Decision logic

Conceptually:

``` text
slot = max(redisNow, nextFreeSlot)
delay = slot - redisNow
queueDepth = delay * leakRate

if queueDepth exceeds configured capacity:
    REJECT
else:
    nextFreeSlot = slot + intervalPerRequest
    ALLOW with delay
```

The gateway holds the request using a timer/delay mechanism and
continues after the returned delay. The actual script and gateway code
determine precise units and bounds.

### Example

If the configured release interval is 100 ms: - First request: delay 0
ms. - Second: 100 ms. - Third: 200 ms. - Fourth: 300 ms. - Fifth: 400
ms. - Next request is rejected if queue depth is full.

### Important trade-off

A delayed request occupies gateway-side resources and adds latency.
Queue capacity must be bounded. This queue mode is evaluated separately
from the atomic multi-policy batch, so quota can be consumed before the
queue later rejects the request.

### How to trace it

1.  Find `LEAKY_BUCKET_QUEUE`.
2.  Inspect the `lbq` key state.
3.  Follow the Lua script that calculates the next free slot and delay.
4.  Trace the gateway path that interprets a delay.
5.  Inspect queue-full rejection behavior.
6.  Run the queue smoothing tests and verify delays are spaced at the
    configured interval.

### Best use

Protecting a slow downstream that must receive requests at a smooth,
controlled rate and can tolerate added latency.

## 8.5 Fixed Window (`FIXED_WINDOW` / `fw`)

### Concept

The time axis is divided into fixed intervals, such as 1-second windows.
Each window has a counter.

### Redis state

``` text
key: rg:{tenant:scope:subject}:api:fw
type: HASH
fields:
  start = current window start
  count = accepted requests in the current window
```

### Decision logic

``` text
windowStart = floor(redisNow / windowDuration) * windowDuration

if stored start != windowStart:
    start = windowStart
    count = 0

if count < limit:
    count = count + 1
    ALLOW
else:
    REJECT
```

The implementation stores the window start inside the hash rather than
embedding a changing timestamp in the Redis key. Redis `TIME` ensures
all gateways agree on the same window.

### Boundary problem

With a limit of 10 requests per second: - 10 requests at the end of one
fixed window can pass. - Another 10 immediately after the boundary can
pass. - Nearly 20 requests can therefore be admitted within a very short
rolling interval.

### How to trace it

1.  Find `FIXED_WINDOW`.
2.  Inspect the `fw` key suffix and hash fields `start`, `count`.
3.  Follow the Lua window calculation using Redis time.
4.  Inspect key TTL.
5.  Run the fixed-window test and boundary-burst test.

### Best use

Low-cost coarse quotas where a boundary spike is acceptable, such as
broad global or abuse counters.

## 8.6 Sliding Window Log (`SLIDING_WINDOW_LOG` / `swl`)

### Concept

Maintain a sorted set of accepted request timestamps. On each request,
remove entries older than the rolling window, count remaining entries
and admit only if the count is below the limit.

### Redis state

``` text
key: rg:{tenant:scope:subject}:api:swl
type: SORTED SET
score: request timestamp
member: unique request identifier
```

### Decision logic

``` text
cutoff = redisNow - windowDuration
remove sorted-set entries with score <= cutoff
count = ZCARD(key)

if count < limit:
    ZADD key redisNow uniqueRequestId
    ALLOW
else:
    REJECT
```

The script must use unique members so simultaneous requests do not
overwrite one another. The actual implementation defines the timestamp
precision and member construction.

### Accuracy and memory

This provides an exact rolling-window count relative to the timestamps
recorded by the script. Memory is O(number of accepted requests within
the window), so a high limit or long window can consume substantial
Redis memory.

### How to trace it

1.  Find `SLIDING_WINDOW_LOG`.
2.  Inspect the sorted-set operations in the Lua script: prune, count,
    insert.
3.  Inspect unique member generation.
4.  Inspect the retry/reset calculation.
5.  Run the sliding-log tests and the boundary test.
6.  Check the test demonstrating that only the configured number pass
    across a fixed-window edge.

### Best use

Small, sensitive limits where strict rolling-window behavior is more
important than memory efficiency, such as payment endpoints.

## 8.7 Sliding Window Counter (`SLIDING_WINDOW_COUNTER` / `swc`)

### Concept

Use the current and previous fixed-window counters and weight the
previous window according to how much of it overlaps the rolling window.

This approximates a rolling window with constant memory.

### Redis state

``` text
key: rg:{tenant:scope:subject}:api:swc
type: HASH
fields:
  start = current fixed-window start
  cur   = current window count
  prev  = previous window count
```

### Decision logic

A common weighted calculation is:

``` text
elapsedFraction = elapsedInCurrentWindow / windowDuration
previousWeight = 1 - elapsedFraction
estimatedRollingCount = cur + prev * previousWeight

if estimatedRollingCount < limit:
    increment cur
    ALLOW
else:
    REJECT
```

The precise rounding, window rotation and TTL behavior are defined by
the repository's Lua script.

### Accuracy trade-off

It removes the obvious fixed-window boundary spike, but assumes requests
in the previous window were evenly distributed. This is an
approximation. The documented comparison test observed a case where the
counter admitted five additional requests at a mid-window point after an
end-of-window burst, while the sliding log admitted none.

### How to trace it

1.  Find `SLIDING_WINDOW_COUNTER`.
2.  Inspect `start`, `cur`, `prev` fields.
3.  Follow the Lua calculation of elapsed fraction and weighted previous
    count.
4.  Inspect window rotation logic.
5.  Run sliding-counter tests, including the documented boundary and
    approximation tests.
6.  Compare with Sliding Window Log to understand the accuracy/memory
    trade-off.

### Best use

High-volume limits with many active users where O(1) memory per key is
preferred and a controlled approximation is acceptable.

## 8.8 How to analyze any algorithm end to end

Use the same investigation checklist for every implementation:

1.  **Policy input:** Find how the API policy maps to algorithm, limit,
    capacity, refill rate or window duration.
2.  **Selection:** Find the enum/code and the factory/registry/strategy
    selection logic.
3.  **Contract:** Find the implementation of `RateLimiter`.
4.  **Key:** Find the key builder and the suffix (`tb`, `lb`, `lbq`,
    `fw`, `swl`, `swc`).
5.  **State:** Identify Redis type and fields.
6.  **Script:** Open the exact Lua resource and annotate each read,
    calculation, write and TTL.
7.  **Time:** Confirm the script uses Redis `TIME`, not gateway
    wall-clock time.
8.  **Atomicity:** Check whether the script is one atomic Redis
    execution and whether the algorithm participates in the multi-policy
    script.
9.  **Decision mapping:** Trace Lua return values to allow/reject/delay
    and HTTP behavior.
10. **Headers:** Verify remaining quota, reset and retry-after
    calculations.
11. **Tests:** Run unit, Lua, concurrency, boundary and gateway
    integration tests.
12. **Metrics:** Confirm algorithm/outcome labels are bounded and
    recorded.
13. **Failure:** Stop Redis or introduce latency and observe configured
    fallback behavior.
14. **Performance:** Run k6 and Redis latency measurements; record
    actual P50/P95/P99 and throughput.

Useful repository searches:

``` bash
grep -R "TOKEN_BUCKET\|LEAKY_BUCKET\|FIXED_WINDOW\|SLIDING_WINDOW" -n .
grep -R "RateLimiter" -n common api-gateway
grep -R "multi_policy" -n .
grep -R "redis.call\|redis.pcall\|TIME" -n common
grep -R "RateLimitGlobalFilter\|PolicyResolver\|GuardedRateLimiter" -n api-gateway
```

## 8.9 Algorithm selection guide

  Requirement                             Recommended algorithm
  --------------------------------------- ------------------------
  User plan quota with burst tolerance    Token Bucket
  Backlog/drain model with allow/reject   Leaky Bucket meter
  Smooth a burst for a slow dependency    Leaky Bucket queue
  Cheapest coarse per-window counter      Fixed Window
  Strict rolling limit for small quota    Sliding Window Log
  Large number of high-volume user keys   Sliding Window Counter

------------------------------------------------------------------------

# 9. End-to-end request workflows

## 9.1 Authenticated order request

1.  Client sends `POST /api/orders` with
    `Authorization: Bearer <token>`.
2.  Load balancer selects one gateway replica.
3.  Spring Security validates JWT signature, issuer and expiry.
4.  Identity filter removes client-supplied identity headers.
5.  Verified `sub`, `tenant`, `plan` and roles are used to establish
    trusted request context.
6.  Gateway maps the route to the `orders` API and target service.
7.  Policy resolver loads all matching policies from the current local
    snapshot.
8.  Guarded limiter enters the bulkhead and circuit-breaker protected
    Redis call.
9.  Redis Lua uses Redis time, reads all relevant states and evaluates
    policies.
10. If all policies pass, state is committed atomically for the
    supported batch.
11. Gateway attaches rate-limit and correlation headers.
12. Gateway routes to order-service.
13. Order-service validates ownership/business input and persists the
    order.
14. Response returns through gateway.
15. Aggregated traffic telemetry is emitted asynchronously to Kafka.

## 9.2 Rejected payment request

1.  Authenticated user calls `POST /api/payments`.
2.  Gateway validates JWT and resolves user, tenant, plan and payment
    API.
3.  Payment-specific limit (example: 10/s/user) is one of the matching
    rules.
4.  Redis script finds the policy exhausted.
5.  The request is rejected before payment-service is called.
6.  Gateway returns HTTP 429 with JSON error and `Retry-After`.
7.  The gateway records rejection metrics and aggregates a traffic
    event.
8.  Monitoring service updates rejected-traffic statistics and can
    generate abuse alerts.

## 9.3 Anonymous login request

1.  Client calls `/auth/login` without a JWT.
2.  Gateway classifies the route as public.
3.  Gateway resolves the caller IP using trusted proxy settings.
4.  IP-based authentication policy is checked in Redis.
5.  If admitted, request is routed to user-service for credential
    verification.
6.  If rejected, gateway returns 429 without invoking user-service.

## 9.4 Redis outage

1.  Gateway attempts the guarded Redis call.
2.  Redis timeout/failure is detected.
3.  Bulkhead/circuit breaker prevents an unbounded backlog of Redis
    commands.
4.  Gateway selects the configured fallback mode for the API.
5.  Fail-open allows the request but marks the response degraded and
    increments fallback metrics.
6.  Fail-closed returns 503 with retry guidance; it is not a 429 because
    the client has not necessarily exceeded a quota.
7.  Alerting reports degraded limiter state.
8.  After Redis recovers, circuit breaker probes and normal enforcement
    resumes.

## 9.5 Policy update

1.  Admin submits policy create/update through the gateway.
2.  Admin role is validated.
3.  Config service validates the rule and persists it in PostgreSQL.
4.  Version is incremented transactionally.
5.  After commit, config service publishes a Kafka policy-update event.
6.  Each gateway instance has its own consumer group and receives the
    update.
7.  Gateway refreshes/validates the full snapshot and applies only a
    newer version.
8.  A five-second version poll acts as a safety net if notification is
    missed.
9.  Subsequent requests use the refreshed policy without restarting the
    gateway.

------------------------------------------------------------------------

# 10. Dynamic policy lifecycle

## 10.1 Policy API

The configuration service supports:

  Method      Endpoint                    Purpose
  ----------- --------------------------- ----------------------------
  POST        `/admin/rate-limits`        Create policy
  GET         `/admin/rate-limits`        List policies
  GET         `/admin/rate-limits/{id}`   Read policy
  PUT         `/admin/rate-limits/{id}`   Replace policy
  DELETE      `/admin/rate-limits/{id}`   Delete policy
  GET / PUT   `/admin/plans`              Read/update plan catalogue

Example policy:

``` json
{
  "scope": "USER",
  "plan": "PREMIUM",
  "api": "payments",
  "tenant": null,
  "algorithm": "TOKEN_BUCKET",
  "capacity": 500,
  "refillRate": 50,
  "timeUnit": "SECONDS",
  "windowAmount": 1,
  "enabled": true
}
```

The exact required fields depend on the algorithm: - Bucket algorithms
require capacity and refill rate. - Window algorithms use window amount
and time unit. - Invalid combinations should be rejected with HTTP 400.

## 10.2 Consistency model

PostgreSQL is the source of truth for policy configuration. Kafka is the
change notification channel. Gateways cache a versioned snapshot and
poll periodically as a repair mechanism.

This is **eventually consistent configuration propagation**, not a
synchronous distributed transaction across all gateway replicas. The
expected propagation interval should be monitored.

## 10.3 Safe update rules

-   Validate a complete snapshot before replacing the active one.
-   Never replace a known-good policy snapshot with a malformed
    snapshot.
-   Apply only monotonically newer versions.
-   Publish update notifications after database commit.
-   Keep polling as a missed-message recovery path.
-   Audit the administrator and update timestamp.

------------------------------------------------------------------------

# 11. Redis data model and atomicity

## 11.1 Why Redis

Redis provides: - Shared state across gateway replicas. - Atomic Lua
script execution. - Low-latency in-memory operations. - TTL-based state
cleanup. - Sorted sets and hashes suited to the algorithms.

## 11.2 Time source

The Lua scripts use Redis `TIME`. If gateway A and gateway B have
slightly different system clocks, the Redis decision remains based on
the same server time source.

JWT expiry validation still depends on host clock correctness; use NTP
for application hosts.

## 11.3 Atomicity

A Lua script executes atomically on the Redis server. Other Redis
commands do not interleave in the middle of that script. This protects
check-and-update logic from races across gateway instances.

For combined policies, the multi-policy script checks all policies first
and commits only if all pass. The documented queue mode is separate and
has the trade-off described above.

## 11.4 TTL and memory

-   TTL is algorithm-specific.
-   Fixed-window state expires after its useful window.
-   Token bucket state can expire after the bucket would naturally
    refill.
-   Sliding log entries are pruned as they fall outside the window.
-   Queue state expires after the queued work drains.
-   Memory use grows with active subjects multiplied by active policies.
-   Do not use an eviction policy that silently evicts live limiter
    state; eviction can reset a quota and permit additional requests.

## 11.5 Redis Cluster caveat

The key builder uses hash tags so keys for one subject can be placed in
one Redis Cluster slot. However, a request may need to check a user key
and a global key, or a tenant key and a user key. Those different
subjects can map to different slots.

The current multi-policy Lua script requires all its keys on one Redis
node. Redis Cluster can return `CROSSSLOT` for a multi-key script
spanning slots. The current documented deployment recommendation is
Redis standalone or Sentinel on one primary, or a redesigned key/policy
partitioning model that guarantees co-location. Do not describe the
current multi-policy implementation as Redis Cluster compatible.

------------------------------------------------------------------------

# 12. Security

## 12.1 Authentication and identity

-   JWTs use RS256.
-   Access token lifetime is documented as 15 minutes.
-   Claims include subject/user ID, tenant, plan, roles, issuer, expiry
    and token ID.
-   User service publishes public key material through
    `/.well-known/jwks.json`.
-   Invalid, expired, tampered, foreign-key and wrong-issuer tokens
    receive a generic 401 response.
-   Gateway strips client-supplied identity headers and reconstructs
    identity from verified claims.

## 12.2 Authorization

-   `USER` and `ADMIN` roles are used.
-   `/admin/**` requires admin authorization at the gateway and in
    backend services.
-   `/internal/**` requires an internal shared secret and is not routed
    publicly.
-   Registration cannot select its own role, plan or tenant.
-   Only an administrator can change a user's plan.

## 12.3 IP trust boundary

-   Only configured trusted proxies may supply forwarded client IP
    information.
-   Set `RATEGUARD_TRUSTED_PROXIES` to the actual load
    balancer/reverse-proxy CIDRs.
-   Never trust arbitrary `X-Forwarded-For` values from the public
    internet.

## 12.4 Data protection

-   Never log passwords, access tokens, private keys or sensitive
    payment payloads.
-   Events and metrics avoid raw IPs and email addresses.
-   User identifiers in telemetry are represented by a short hash where
    applicable.
-   Metric tags use bounded dimensions to avoid cardinality explosions.
-   Store `.env`, JWT private keys and internal tokens outside source
    control.

## 12.5 Compliance boundary

This repository is a learning/reference platform. It does not claim PCI
DSS, SOC 2, ISO 27001 or other formal compliance certification. A real
financial deployment requires organization-specific security review,
threat modeling, audit retention, key management, data classification,
vulnerability management, disaster recovery and compliance controls.

------------------------------------------------------------------------

# 13. HTTP behavior and API contract

## 13.1 HTTP status behavior

  Status      Meaning in RateGuard
  ----------- ------------------------------------------------------------
  200 / 201   Successful business or admin request
  400         Invalid request or invalid policy
  401         Missing/invalid/expired authentication where required
  403         Authenticated but not authorized
  404         Resource not found or not owned, depending on API contract
  429         Caller exceeded a configured rate limit
  503         Dependency unavailable or fail-closed limiter decision
  504         Downstream request timed out

## 13.2 Example 429 body

``` json
{
  "timestamp": "2026-11-27T10:00:00Z",
  "status": 429,
  "error": "Too Many Requests",
  "message": "API rate limit exceeded",
  "path": "/api/orders",
  "retryAfterSeconds": 1
}
```

## 13.3 Headers

Limited routes expose:

-   `X-RateLimit-Limit`
-   `X-RateLimit-Remaining`
-   `X-RateLimit-Reset` (epoch seconds)
-   `RateLimit-Limit`
-   `RateLimit-Remaining`
-   `RateLimit-Reset` (delta seconds)
-   `Retry-After` on 429
-   `X-RateLimit-Status: degraded` when the limiter dependency could not
    be consulted and fallback policy was applied
-   `X-Correlation-Id` for request traceability

The headers describe the most restrictive matching policy. On
fail-closed Redis failure, the response is 503, not 429.

## 13.4 API reference

See [`docs/API.md`](docs/API.md) for the detailed route list. Main
endpoints include:

-   `POST /auth/register`
-   `POST /auth/login`
-   `GET /users/me`
-   `POST /api/orders`
-   `GET /api/orders/{id}`
-   `POST /api/payments`
-   `GET /api/payments/{id}`
-   `/admin/rate-limits`
-   `/admin/plans`
-   `/admin/stats/summary`
-   `/admin/stats/redis-health`
-   `/admin/stats/alerts`

------------------------------------------------------------------------

# 14. Java and microservices design patterns

This section distinguishes patterns clearly represented by the
architecture from patterns that should not be claimed as implemented
without checking the corresponding source code.

## 14.1 Java design patterns

### Strategy Pattern --- rate-limiting algorithms

**Where:** `RateLimiter` abstraction and concrete algorithm
implementations.

**Why:** the gateway can select Token Bucket, Leaky Bucket, Fixed Window
or Sliding Window behavior without embedding every algorithm into one
giant conditional block.

**Benefit:** algorithm implementations can be tested independently and
extended with new strategies.

### Factory / Registry Pattern --- algorithm selection

**Where:** the component that maps the policy's algorithm code to a
concrete limiter/script implementation.

**Why:** centralizes algorithm selection and avoids scattering `if/else`
or `switch` statements across the request filter.

**Verification:** confirm the exact factory/registry class name in the
current source before referencing it in a code walkthrough.

### Adapter Pattern --- Redis script integration

**Where:** the gateway limiter implementation that translates the common
rate-limit contract into Redis keys, script arguments and result
objects.

**Why:** hides Redis-specific details from the higher-level gateway
filter.

### Decorator / Wrapper Pattern --- `GuardedRateLimiter`

**Where:** `GuardedRateLimiter` around the underlying limiter call.

**Why:** adds timeout, bulkhead, circuit-breaker and fallback behavior
without changing the core algorithm's admission logic.

### Builder / Value Object style --- Redis keys and policy objects

**Where:** `RedisKeyBuilder`, rule/policy DTOs and decision types.

**Why:** creates validated, deterministic data structures and keeps key
construction consistent.

### Template Method / Script-driven algorithm execution --- use carefully

The Lua scripts share a general execution shape (read state, calculate,
decide, update, return), but do not claim a formal Template Method
implementation unless the Java source actually has a superclass with
overridable steps. The algorithm logic is primarily in distinct Lua
scripts.

## 14.2 Microservices architecture patterns

### API Gateway Pattern

All external client traffic enters through Spring Cloud Gateway. The
gateway performs authentication, rate limiting and routing.

### Database per Service / Service-owned schema

User, order, payment and configuration data are separated by service
schema in the shared PostgreSQL deployment. This gives migration
ownership boundaries, although a shared PostgreSQL server is not the
same isolation as physically independent databases.

### Event-Driven Architecture

Kafka carries policy update notifications, aggregated traffic telemetry
and alert events. The request path does not wait for monitoring
consumers.

### Cache-Aside / Local Snapshot Pattern

Gateways use a local policy snapshot/cache and refresh it on versioned
notifications or periodic polling. PostgreSQL remains the source of
truth.

### Circuit Breaker Pattern

Resilience4j circuit breaker prevents repeated calls to an unhealthy
Redis dependency and allows recovery probes.

### Bulkhead Pattern

A bounded concurrency bulkhead limits in-flight Redis operations so a
slow dependency cannot consume unbounded gateway resources.

### Fail-Open / Fail-Closed Policy Pattern

Fallback behavior is selected per API according to risk.
Availability-oriented APIs can fail open; payment APIs default to fail
closed.

### Centralized Configuration / Dynamic Configuration

Policy definitions are stored centrally and distributed to gateways
without restarting them.

### Health Check and Observability Pattern

Actuator health, Micrometer metrics, Prometheus scraping, Grafana
dashboards and correlation IDs support operations.

### Idempotency Pattern

Payment creation requires an `Idempotency-Key`, allowing safe replay of
the same simulated operation.

### CQRS-like Read Model --- limited scope

Monitoring statistics are built from asynchronous events and exposed
through read-oriented APIs. This resembles a CQRS read model, but the
project should not be described as a complete CQRS architecture unless
command/query separation and event consistency guarantees are
implemented across the domain.

## 14.3 Patterns not to claim as implemented

-   **Saga:** no distributed business transaction across order/payment
    services is established by the documented project.
-   **Transactional Outbox:** do not claim this unless the code persists
    an outbox record in the same database transaction and a relay
    publishes it.
-   **Service Mesh:** no service-mesh control plane is part of this
    repository.
-   **Full CQRS/Event Sourcing:** monitoring uses events, but the core
    business services are not documented as event-sourced.
-   **Exactly-once Kafka processing:** do not claim exactly-once
    end-to-end semantics. Events are best-effort/aggregated and
    consumers must tolerate duplicates or loss according to the
    implemented delivery model.

------------------------------------------------------------------------

# 15. Reliability and failure handling

## 15.1 Fail-open vs fail-closed

  -----------------------------------------------------------------------------
  Mode           Behavior       Protects       Risk           Suitable use
  -------------- -------------- -------------- -------------- -----------------
  Fail-open      Allow request  API            Temporary      Lower-risk
                 if Redis       availability   absence of     reads/orders
                 cannot be                     rate limiting  depending on
                 consulted                                    business risk

  Fail-closed    Reject with    Downstream     API becomes    Payments and
                 503 + retry    capacity and   unavailable    safety-critical
                 guidance       safety         while Redis is operations
                                               down           
  -----------------------------------------------------------------------------

The documented defaults are fail-open generally and fail-closed for
payments. The response is marked degraded and fallback metrics are
recorded.

## 15.2 Guarded Redis call

The documented protection layers include:

1.  **Timeout:** limiter call has a short bounded timeout (documented
    150 ms).
2.  **Bulkhead:** limits concurrent Redis operations and rejects excess
    work quickly.
3.  **Circuit breaker:** opens after configured failure rate and uses
    half-open probes to test recovery.
4.  **Lettuce disconnected behavior:** `REJECT_COMMANDS` avoids building
    an unbounded queue of commands while disconnected.
5.  **Explicit error classification:** invalid policy/request errors are
    not hidden as Redis availability failures.

Exact thresholds should be checked in the active configuration before
production use.

## 15.3 Failure matrix

  -----------------------------------------------------------------------
  Failure                 Expected behavior       Operational action
  ----------------------- ----------------------- -----------------------
  Redis unavailable       Per-API                 Alert, inspect Redis
                          fail-open/closed        health, verify recovery
                          fallback                

  Redis slow              Timeout and circuit     Inspect latency,
                          breaker                 network and saturation

  Redis                   Fail fast to configured Scale/size gateway and
  connection/bulkhead     fallback                Redis; inspect
  full                                            concurrency

  Kafka unavailable       Events dropped and      Restore broker; inspect
                          counted; requests       drop metrics
                          continue                

  Gateway replica fails   Load balancer uses      Replace replica and
                          healthy replicas; Redis inspect health
                          state shared            

  Invalid policy          Reject update; retain   Correct policy and
                          last good snapshot      republish

  Config service          Gateways keep last good Restore service; poll
  unavailable             snapshot/defaults       heals missed updates

  Downstream unavailable  Gateway returns 503/504 Restore service and
                                                  inspect dependency

  Redis failover          Reconnect and apply     Verify state
                          fallback during         loss/replay impact
                          transition              
  -----------------------------------------------------------------------

------------------------------------------------------------------------

# 16. Running the project

## 16.1 Prerequisites

-   Docker Engine and Docker Compose plugin.
-   JDK 21.
-   Maven.
-   Node.js 20+ for dashboard development.
-   Python and `redis` package if running the standalone Lua test
    runner.

## 16.2 Configure environment

``` bash
cp .env.example .env
```

Edit **every** secret and environment-specific value in `.env`. Do not
commit the populated `.env`.

Generate the RS256 key material:

``` bash
sh deploy/scripts/gen-jwt-key.sh
```

The generated key directory is intended to be ignored by Git.

## 16.3 Build and start

``` bash
docker compose --env-file .env -f deploy/docker-compose.yml up -d --build
docker compose -f deploy/docker-compose.yml ps
```

Wait until health checks report healthy services.

## 16.4 Local endpoints

  Component               URL
  ----------------------- -------------------------
  API Gateway             `http://localhost:8080`
  React console / Nginx   `http://localhost:8088`
  Grafana                 `http://localhost:3000`
  Prometheus              `http://localhost:9090`

Backend service ports are intentionally not published as public host
entry points in the documented compose topology. Route client traffic
through the gateway.

## 16.5 Register and login

``` bash
GW=http://localhost:8080

curl -i -X POST "$GW/auth/register" \
  -H 'Content-Type: application/json' \
  -d '{"email":"me@example.com","password":"password-123456"}'

TOKEN=$(curl -s "$GW/auth/login" \
  -H 'Content-Type: application/json' \
  -d '{"email":"me@example.com","password":"password-123456"}' \
  | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')

curl -i "$GW/users/me" \
  -H "Authorization: Bearer $TOKEN"
```

## 16.6 Create an order

``` bash
curl -i -X POST "$GW/api/orders" \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"description":"Widget","amountCents":1250,"currency":"EUR"}'
```

## 16.7 Create a payment simulation

``` bash
curl -i -X POST "$GW/api/payments" \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $(uuidgen)" \
  -d '{"amountCents":5000,"currency":"EUR"}'
```

Use a new idempotency key for a new payment operation. Reuse the same
key only when intentionally testing replay behavior.

## 16.8 Demonstrate payment rate limiting

``` bash
for i in $(seq 1 30); do
  curl -s -o /dev/null -w "%{http_code} " \
    -X POST "$GW/api/payments" \
    -H "Authorization: Bearer $TOKEN" \
    -H 'Content-Type: application/json' \
    -H "Idempotency-Key: k-$i-$RANDOM$RANDOM" \
    -d '{"amountCents":1,"currency":"EUR"}'
done
echo
```

Observe successful responses and 429s according to the active policy and
algorithm. The exact count in a quick shell loop depends on elapsed time
and the configured refill/window semantics.

## 16.9 React dashboard development mode

``` bash
cd dashboard
npm install
npm run dev
```

The Vite development server is documented at `http://localhost:5173` and
proxies `/gw` to the gateway at `http://localhost:8080`.

------------------------------------------------------------------------

# 17. Testing strategy

## 17.1 Run full Maven verification

``` bash
mvn clean verify
```

Docker must be running for Testcontainers-based integration tests that
use Redis, PostgreSQL and Kafka.

## 17.2 Run Lua suites independently

``` bash
pip install redis
sh scripts/test-lua.sh
```

This script runs the Lua suites against a real Redis instance and does
not require Java. Ensure the expected Redis endpoint is available as
described by the script.

## 17.3 Test categories

  -----------------------------------------------------------------------
  Test area                           What it validates
  ----------------------------------- -----------------------------------
  Algorithm unit/Lua tests            Correct state transitions and
                                      decisions

  Boundary tests                      Fixed-window spike and sliding
                                      behavior

  Concurrency tests                   No race-induced over-admission
                                      beyond algorithm semantics

  Multi-user tests                    Independent user quotas

  Multi-policy tests                  Rejected batch does not partially
                                      consume other batched quotas

  Multi-instance tests                Gateway replicas share Redis state

  Gateway integration                 429 body, headers, route
                                      enforcement and API-specific rules

  Security tests                      Valid/invalid/expired/tampered JWT
                                      and identity spoofing

  Config service tests                Policy persistence, versioning and
                                      admin protection

  Kafka tests                         Publish/consume and broker outage
                                      behavior

  Redis outage tests                  Timeout, unavailable, saturated and
                                      recovery modes
  -----------------------------------------------------------------------

## 17.4 Important test interpretation

Token Bucket and Leaky Bucket meter can admit a small number beyond the
instantaneous capacity during a test if tokens/water drain while the
test is running. Interpret results using the algorithm's actual time
semantics, not a simplistic fixed count.

Sliding Window Log is exact relative to recorded timestamps but consumes
O(limit) memory. Sliding Window Counter is approximate. Queue mode
should be tested for delay spacing and queue-full behavior.

------------------------------------------------------------------------

# 18. Performance testing

The repository includes k6 scenarios under `perf/`.

## 18.1 Scenarios

-   100 concurrent users.
-   1,000 concurrent users.
-   10,000 requests/second target profile.
-   One abusive user.
-   Many users sending equal traffic.
-   Sudden burst traffic.

## 18.2 Measurements to record

  Metric                         Why it matters
  ------------------------------ --------------------------------
  Throughput (requests/second)   Platform capacity
  P50 latency                    Typical user experience
  P95 latency                    Tail experience for most users
  P99 latency                    Worst-case tail behavior
  429 percentage                 Enforcement and quota behavior
  Redis latency                  Limiter dependency cost
  CPU / memory                   Resource saturation
  Gateway active connections     Concurrency pressure
  Kafka consumer lag             Monitoring freshness
  Database pool utilization      Downstream pressure

## 18.3 Benchmark discipline

-   Run on a documented CPU, memory, network and Redis topology.
-   Warm up before measuring.
-   Separate allowed and rejected request workloads.
-   Run each scenario several times.
-   Report median and variance, not only the best run.
-   Compare algorithms with equivalent limits and time windows.
-   Do not report the 10,000 requests/second target as achieved unless
    measured.
-   Store results in `perf/README.md` with date, commit, machine size
    and configuration.

------------------------------------------------------------------------

# 19. Monitoring and observability

## 19.1 Metrics

The documented Micrometer metrics include:

  --------------------------------------------------------------------------------------------
  Metric                                                   Purpose
  -------------------------------------------------------- -----------------------------------
  `rateguard_requests_total{api,plan,algorithm,outcome}`   Total allowed/rejected decisions

  `rateguard_http_429_total{api}`                          Rate-limit rejections

  `rateguard_limiter_duration_seconds`                     Rate-limiter execution latency

  `rateguard_redis_latency_seconds`                        Redis call latency

  `rateguard_redis_failures_total{cause}`                  Redis failure classification

  `rateguard_limiter_fallback_total{mode,cause}`           Fail-open/closed decisions

  `rateguard_redis_circuit_state`                          Circuit-breaker state

  `rateguard_policy_version`                               Active policy version

  `rateguard_events_sent_total`                            Event publishing success

  `rateguard_events_dropped_total`                         Best-effort telemetry drops

  `rateguard_events_failed_total`                          Event publishing errors
  --------------------------------------------------------------------------------------------

## 19.2 Dashboard panels

The provisioned Grafana dashboard is named **RateGuard - Rate Limiting
Overview** and is intended to show:

-   Total requests.
-   Allowed versus rejected traffic.
-   HTTP 429 rate.
-   Limiter execution latency.
-   Redis latency and failure state.
-   Fallback mode counts.
-   Policy version.
-   Event publishing and dropping.
-   Alerts.

Prometheus alert rules are located in `deploy/prometheus/rules.yml`.

## 19.3 Logs and tracing

-   Responses carry `X-Correlation-Id`.
-   Use structured logs with correlation/trace IDs.
-   OpenTelemetry tracing is wired in the gateway but disabled by
    default.
-   Configure `TRACING_SAMPLING_PROBABILITY` and
    `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` when an OTLP collector is
    available.
-   The compose stack does not include an OpenTelemetry collector by
    default.

## 19.4 Cardinality control

Never use raw user ID, email, IP address, request ID or arbitrary URL as
Prometheus labels. Prefer bounded labels such as API name, plan,
algorithm and outcome. High-cardinality details belong in
access-controlled logs or traces, with appropriate hashing/redaction.

------------------------------------------------------------------------

# 20. Production deployment considerations

1.  **Redis high availability:** use Sentinel or a managed Redis service
    with replicas. Redis replication is asynchronous; failover can lose
    recent counter updates and briefly grant extra quota.
2.  **Redis Cluster limitation:** the current multi-policy atomic script
    needs all keys on one Redis node. Cross-slot requests fail with
    `CROSSSLOT`. Do not deploy this exact combined-policy design on
    Redis Cluster without redesign.
3.  **Redis memory:** estimate active subjects × matching policies ×
    state size. Avoid eviction policies that discard active limiter
    keys. Alert well before memory exhaustion.
4.  **Global hot key:** a single global counter can become a
    serialization point. Benchmark it and consider partitioned budgets
    or hierarchical quota designs if throughput requires it.
5.  **Fail-open/closed:** fail closed for payments and other high-risk
    APIs; select fail-open only where availability is more important
    than temporary quota enforcement.
6.  **Trusted proxies:** configure actual load balancer CIDRs so IP
    policies see the original client IP safely.
7.  **TLS:** terminate TLS at a trusted edge and use TLS for internal
    hops where the threat model requires it.
8.  **Secrets:** store JWT private key, database credentials, Redis
    credentials and internal tokens in a secret manager; rotate them.
9.  **Kafka:** use appropriate replication, ACLs, TLS, retention and
    monitoring. Events are best-effort and must not block request
    processing.
10. **Monitoring service state:** its rolling statistics are in-memory
    per instance. Run one instance or externalize aggregation state
    before scaling.
11. **JWT key rotation:** overlapping multi-key rotation is not
    implemented; design a safe old/new key overlap before production.
12. **Clock synchronization:** Redis time drives limiter decisions; keep
    host clocks synchronized for JWT expiry, logs and tracing.
13. **Policy propagation:** monitor gateway policy version and
    propagation lag. Keep a last-known-good snapshot.
14. **Database ownership:** the project uses service schemas in one
    PostgreSQL deployment. Production isolation may require separate
    databases/credentials and independent backup/restore boundaries.
15. **Payment scope:** payment-service is a simulation. Do not connect
    it to real payment rails without a full security, compliance,
    idempotency, reconciliation and disaster-recovery design.
16. **Load testing:** establish capacity from repeatable benchmark
    results; do not infer capacity from local Docker runs.
17. **Operational runbooks:** document Redis failover, Kafka lag,
    gateway saturation, bad policy rollback and key rotation procedures.

------------------------------------------------------------------------

# 21. Verification status and known limitations

The status below reflects the repository's documented
development/verification notes. Re-run the commands on the current
commit and environment before treating any item as verified in a new
release.

## 21.1 Documented verification

  -----------------------------------------------------------------------
  Area                                Documented status
  ----------------------------------- -----------------------------------
  Lua scripts                         Executed against Redis 7.0.15; 67
                                      checks reported passing across four
                                      Python suites

  Lua concurrency                     Includes 1,000-way concurrency and
                                      multi-process gateway simulations

  `common` module                     Compiled with Java 21 `javac` and
                                      exercised

  Monitoring logic                    `StatsService` and `AbuseDetector`
                                      logic exercised against Spring
                                      annotation stubs

  React dashboard                     `npm run build` completed with Vite

  YAML / JSON / XML / shell / Node /  Syntax or structure checked
  k6 files                            

  Docker Compose dependency           Checked for valid `depends_on`
  references                          targets
  -----------------------------------------------------------------------

## 21.2 Not verified in the documented authoring environment

  -----------------------------------------------------------------------
  Area                                Status / action
  ----------------------------------- -----------------------------------
  Spring Boot modules                 Written but not compiled in the
                                      documented authoring environment

  JUnit / Testcontainers tests        Written but not run there

  Docker images / full Compose stack  Not started there

  Kafka / PostgreSQL / Redis /        Not proven by a complete stack run
  Grafana runtime integration         there

  Redis Sentinel failover             Not exercised

  Redis Cluster multi-policy behavior Known cross-slot limitation; not
                                      supported by current batch design

  Throughput and latency              Not measured

  Dependency versions                 Must be confirmed by first Maven
                                      build
  -----------------------------------------------------------------------

## 21.3 Known implementation limitations

-   Combined atomic multi-policy checks require one Redis node; Redis
    Cluster can return `CROSSSLOT`.
-   Redis asynchronous replication may lose the latest counters on
    failover.
-   Sliding Window Counter is approximate; the documented test includes
    a worst-case example with 50% over-admission relative to the true
    rolling count.
-   Queueing Leaky Bucket is outside the atomic batch and can consume
    quota before queue rejection.
-   Monitoring statistics are in memory per instance; multi-instance
    scaling needs shared aggregation state.
-   JWT overlapping key rotation is not implemented.
-   Access tokens cannot be revoked before expiry using the current
    documented token model.
-   Payment service is a simulation; no money moves.
-   At most eight policies are enforced per request.
-   No measured throughput/latency result is claimed.

## 21.4 First verification commands

Run these on a clean development machine:

``` bash
mvn clean verify
sh scripts/test-lua.sh
npm --prefix dashboard install
npm --prefix dashboard run build
```

Then configure `.env`, generate JWT keys and start Docker Compose.
Record any failures, dependency corrections and actual test outcomes in
`DEVELOPMENT_PROGRESS.md`.

------------------------------------------------------------------------

# 22. Repository map and further documentation

``` text
rateguard/
├── api-gateway/              # Gateway, security, policy resolution and limiters
├── common/                   # Shared contracts, key builder and Lua resources
├── dashboard/                # React admin/monitoring console
├── deploy/                   # Docker Compose, Prometheus and Grafana assets
├── docs/
│   ├── API.md
│   ├── ALGORITHM_COMPARISON.md
│   ├── FAILURE_HANDLING.md
│   ├── INTERVIEW_QA.md
│   ├── TROUBLESHOOTING.md
│   └── postman/
├── monitoring-service/       # Kafka consumers, statistics and abuse detection
├── order-service/            # Order APIs
├── payment-service/          # Payment simulation and idempotency
├── perf/                     # k6 performance scenarios
├── rate-limit-config-service/# Policy CRUD, persistence and versioning
├── scripts/                  # Lua test runner and utilities
├── service-security/         # Shared servlet security configuration
├── user-service/             # Registration, login, JWT and JWKS
├── .env.example
├── DEVELOPMENT_PROGRESS.md
├── pom.xml
└── README.md
```

Related documents:

-   [API reference](docs/API.md)
-   [Algorithm comparison](docs/ALGORITHM_COMPARISON.md)
-   [Failure handling](docs/FAILURE_HANDLING.md)
-   [Interview Q&A](docs/INTERVIEW_QA.md)
-   [Troubleshooting](docs/TROUBLESHOOTING.md)
-   [Performance testing guide](perf/README.md)
-   [Development progress and verification log](DEVELOPMENT_PROGRESS.md)

------------------------------------------------------------------------

# 23. Suggested architecture interview walkthrough

Use this sequence to explain RateGuard in a technical interview:

1.  **Business problem:** a global quota alone allows one heavy user to
    consume the platform budget. We need global protection plus per-user
    fairness.
2.  **HLD:** all external traffic enters Spring Cloud Gateway. The
    gateway authenticates, resolves policies, checks Redis and forwards
    only allowed requests.
3.  **C4:** explain Context (users/admins/infrastructure), Containers
    (gateway/services/stores), Components (resolver/guarded
    limiter/scripts) and Code (`RateLimiter`, key builder and Lua
    implementations).
4.  **Distributed state:** local JVM counters do not work across gateway
    replicas. Redis provides shared state and Lua makes each
    check/update atomic.
5.  **Algorithms:** Token Bucket for bursts, Fixed Window for low cost,
    Sliding Log for exact rolling limits, Sliding Counter for O(1)
    approximate limits, Leaky Meter for backlog admission and Leaky
    Queue for smoothing.
6.  **Policy composition:** a payment request may need to pass global,
    tenant, plan, user, API and service policies. The multi-policy
    script checks and commits supported policies atomically.
7.  **Security:** identity comes from verified RS256 JWT claims; spoofed
    identity headers are removed. IP identity is trusted only through
    configured proxies.
8.  **Dynamic configuration:** PostgreSQL is source of truth; Kafka
    announces updates; gateway snapshots are versioned and polled as a
    safety net.
9.  **Resilience:** Redis calls have timeout, bulkhead and circuit
    breaker. Payments fail closed with 503; lower-risk APIs may fail
    open and report degraded status.
10. **Observability:** Micrometer, Prometheus, Grafana, correlation IDs,
    Kafka telemetry and abuse alerts.
11. **Trade-offs:** Redis Cluster cross-slot issue, asynchronous
    failover counter loss, sliding-counter approximation, queueing
    latency and in-memory monitoring aggregation.
12. **Verification honesty:** distinguish executed Lua/React checks from
    Spring/Testcontainers/full-stack tests that still need to be run on
    the current commit.

### 30-second summary

"RateGuard is a distributed rate-limiting platform built with Java 21,
Spring Boot and Spring Cloud Gateway. It applies global, per-user,
per-plan, per-IP, per-API, tenant and service quotas before routing
requests. Redis Lua scripts provide atomic distributed decisions across
gateway replicas, with Token Bucket, Leaky Bucket, Fixed Window and
Sliding Window variants. JWT establishes trusted identity, PostgreSQL
stores dynamic policies, Kafka distributes policy notifications and
telemetry, and Prometheus/Grafana plus a React console provide
observability and administration. The design also includes explicit
Redis failure modes, with a documented Redis Cluster cross-slot
limitation that must be addressed before using the current multi-policy
script on Cluster."

------------------------------------------------------------------------

**Documentation maintenance:** Update this README whenever an algorithm,
policy dimension, security behavior, API contract, dependency version,
deployment topology or verification result changes. Keep measured
performance numbers and verification status tied to a commit and test
environment.
