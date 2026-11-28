// All calls go through the gateway under /gw. The token lives in sessionStorage: it disappears when the tab closes.
const BASE = '/gw';
const KEY = 'rateguard_token';

export function getToken() {
  return sessionStorage.getItem(KEY);
}

export function setToken(token) {
  if (token) sessionStorage.setItem(KEY, token);
  else sessionStorage.removeItem(KEY);
}

export function claims(token) {
  try {
    const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    return JSON.parse(atob(payload));
  } catch {
    return {};
  }
}

export class ApiError extends Error {
  constructor(status, message, retryAfter) {
    super(message);
    this.status = status;
    this.retryAfter = retryAfter;
  }
}

async function request(path, options = {}) {
  const token = getToken();
  const res = await fetch(BASE + path, {
    ...options,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}), ...(options.headers || {}) }
  });
  if (res.status === 204) return null;
  const text = await res.text();
  const body = text ? safeJson(text) : null;
  if (!res.ok) {
    if (res.status === 401 && path !== '/auth/login') setToken(null);
    const retryAfter = res.headers.get('Retry-After');
    throw new ApiError(res.status, (body && body.message) || `Request failed (${res.status})`, retryAfter ? Number(retryAfter) : undefined);
  }
  return body;
}

function safeJson(text) {
  try {
    return JSON.parse(text);
  } catch {
    return { message: text.slice(0, 200) };
  }
}

export const api = {
  login: (email, password) => request('/auth/login', { method: 'POST', body: JSON.stringify({ email, password }) }),
  summary: (minutes) => request(`/admin/stats/summary?minutes=${minutes}`),
  redisHealth: () => request('/admin/stats/redis-health'),
  alerts: () => request('/admin/stats/alerts?limit=20'),
  listPolicies: () => request('/admin/rate-limits'),
  createPolicy: (p) => request('/admin/rate-limits', { method: 'POST', body: JSON.stringify(p) }),
  updatePolicy: (id, p) => request(`/admin/rate-limits/${id}`, { method: 'PUT', body: JSON.stringify(p) }),
  deletePolicy: (id) => request(`/admin/rate-limits/${id}`, { method: 'DELETE' })
};
