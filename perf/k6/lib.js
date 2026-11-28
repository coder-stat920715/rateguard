import http from 'k6/http';
import { SharedArray } from 'k6/data';
import { Rate, Trend } from 'k6/metrics';

export const BASE = __ENV.BASE_URL || 'http://localhost:8080';

// 200/201 = served, 429 = rate limited (expected under load), anything else is a real failure.
http.setResponseCallback(http.expectedStatuses(200, 201, 429));

export const rateLimited = new Rate('rate_limited');
export const serverErrors = new Rate('server_errors');
export const servedLatency = new Trend('served_latency', true);

// tokens.json is produced by perf/seed-tokens.mjs. Tokens live 15 minutes: seed right before a run.
export const tokens = new SharedArray('tokens', () => JSON.parse(open(__ENV.TOKENS_FILE || './tokens.json')));

export function authHeaders(token) {
  return { headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' } };
}

export function call(token, tag) {
  const res = http.get(`${BASE}/api/orders`, { ...authHeaders(token), tags: { who: tag || 'user' } });
  rateLimited.add(res.status === 429);
  serverErrors.add(res.status >= 500);
  if (res.status === 200) servedLatency.add(res.timings.duration);
  return res;
}
