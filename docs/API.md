# API reference

All client traffic goes through the gateway (`http://localhost:8080`). Every service also serves OpenAPI/Swagger UI at `/swagger-ui.html`
(inside the Docker network; backend services are not published). Errors use one shape:
`{"timestamp","status","error","message","path"}` (429 and 503 add `retryAfterSeconds`).

Authentication: `Authorization: Bearer <accessToken>` from `POST /auth/login`. Roles: `USER`, `ADMIN`.

## Auth and users (user-service)
| Method | Path | Auth | Description |
|---|---|---|---|
| POST | `/auth/register` | none (IP-limited) | `{"email","password"}` (password 12-72 chars). Always creates a `USER` on plan `BASIC` |
| POST | `/auth/login` | none (IP-limited) | returns `{"accessToken","tokenType":"Bearer","expiresInSeconds"}` |
| GET | `/users/me` | user | profile: id, tenant, email, role, plan |
| PUT | `/admin/users/{id}/plan` | ADMIN | `{"plan":"BASIC\|PREMIUM\|ENTERPRISE"}` |
| GET | `/.well-known/jwks.json` | internal only (not routed) | public key for token verification |

## Orders (order-service)
| Method | Path | Description |
|---|---|---|
| POST | `/api/orders` | `{"description","amountCents","currency"}` -> 201. Owner = JWT subject |
| GET | `/api/orders/{id}` | own orders only; someone else's id returns 404 |
| GET | `/api/orders?page=&size=` | own orders, newest first (size <= 100) |

## Payments (payment-service, simulation)
| Method | Path | Description |
|---|---|---|
| POST | `/api/payments` | header `Idempotency-Key` (8-64 chars) required. `{"orderId"?,"amountCents","currency"}` -> 201 (new) or 200 (replay of the same key). Declined above the single-payment limit |
| GET | `/api/payments/{id}` | own payments only |

## Rate-limit policies (rate-limit-config-service, ADMIN)
| Method | Path | Description |
|---|---|---|
| POST | `/admin/rate-limits` | create |
| GET | `/admin/rate-limits` | list all (including disabled) |
| GET | `/admin/rate-limits/{id}` | read |
| PUT | `/admin/rate-limits/{id}` | replace |
| DELETE | `/admin/rate-limits/{id}` | delete |
| GET / PUT | `/admin/plans`, `/admin/plans/{code}` | subscription plan catalogue |

Policy body:
```json
{ "scope": "USER", "plan": "PREMIUM", "api": "payments", "tenant": null,
  "algorithm": "TOKEN_BUCKET", "capacity": 500, "refillRate": 50, "timeUnit": "SECONDS", "windowAmount": 1, "enabled": true }
```
* `scope`: `GLOBAL TENANT PLAN CUSTOMER USER IP API SERVICE`; omitted = `USER` if `plan` or `api` is set, otherwise `GLOBAL`.
* `plan`: `BASIC PREMIUM ENTERPRISE` or omitted (any). `api`: `orders payments auth users config stats`... or omitted (all); for scope `SERVICE`, the microservice name.
* Bucket algorithms (`TOKEN_BUCKET`, `LEAKY_BUCKET`, `LEAKY_BUCKET_QUEUE`) need `refillRate` (per `timeUnit`); window algorithms (`FIXED_WINDOW`, `SLIDING_WINDOW_LOG`, `SLIDING_WINDOW_COUNTER`) use `windowAmount x timeUnit`.
* `timeUnit`: `SECONDS` (default), `MINUTES`, `HOURS`. Invalid combinations return 400.
* Responses include the canonical form (`refillPerSecond`, `windowSeconds`), `version` (global policy version at the last change) and `updatedBy`.
* Several policies may match one request; **all** must pass. Two policies that resolve to the same Redis key keep only the stricter. At most 8 policies are enforced per request.

## Monitoring (monitoring-service, ADMIN)
| Method | Path | Description |
|---|---|---|
| GET | `/admin/stats/summary?minutes=60` | totals, rejected %, active users, series per minute, breakdowns by plan / algorithm / API, top rejected APIs, top offenders (hashed) |
| GET | `/admin/stats/top-rejected?minutes=60` | APIs receiving the most rejections |
| GET | `/admin/stats/redis-health` | per-gateway Redis circuit state and last report |
| GET | `/admin/stats/alerts?limit=50` | suspicious traffic and repeated abuse alerts |

## Internal (never routed, shared secret `X-Internal-Token`)
`GET /internal/policies?sinceVersion=N` on the config service -> 200 with `{"version","policies":[...]}` or 204 when `N` is current.

## Kafka topics
| Topic | Producer | Events |
|---|---|---|
| `rateguard.traffic` | gateways | `TRAFFIC_SUMMARY` (per api/plan/algorithm every 5 s), `RATE_LIMIT_EXCEEDED` (aggregated per user and API), `QUOTA_UTILIZATION` (>= 80% used) |
| `rateguard.alerts` | monitoring-service | `SUSPICIOUS_TRAFFIC`, `REPEATED_ABUSE` |
| `rateguard.policy-updates` | config-service | `POLICY_UPDATED` (after the database commit) |
