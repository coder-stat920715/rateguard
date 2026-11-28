import React, { useState } from 'react';
import { api } from '../api.js';
import { usePolling } from '../hooks.js';

const ALGORITHMS = ['TOKEN_BUCKET', 'LEAKY_BUCKET', 'LEAKY_BUCKET_QUEUE', 'FIXED_WINDOW', 'SLIDING_WINDOW_LOG', 'SLIDING_WINDOW_COUNTER'];
const BUCKET = ['TOKEN_BUCKET', 'LEAKY_BUCKET', 'LEAKY_BUCKET_QUEUE'];
const SCOPES = ['', 'GLOBAL', 'TENANT', 'PLAN', 'CUSTOMER', 'USER', 'IP', 'API', 'SERVICE'];
const PLANS = ['', 'BASIC', 'PREMIUM', 'ENTERPRISE'];
const UNITS = ['SECONDS', 'MINUTES', 'HOURS'];

const EMPTY = { scope: '', plan: '', api: '', tenant: '', algorithm: 'TOKEN_BUCKET', capacity: 100, refillRate: 100, timeUnit: 'SECONDS', windowAmount: 1, enabled: true };

function describe(p) {
  return BUCKET.includes(p.algorithm) ? `${p.refillPerSecond}/s refill` : `per ${p.windowSeconds}s window`;
}

function toRequest(f) {
  const bucket = BUCKET.includes(f.algorithm);
  const body = {
    algorithm: f.algorithm,
    capacity: Number(f.capacity),
    timeUnit: f.timeUnit,
    enabled: f.enabled
  };
  if (f.scope) body.scope = f.scope;
  if (f.plan) body.plan = f.plan;
  if (f.api.trim()) body.api = f.api.trim();
  if (f.tenant.trim()) body.tenant = f.tenant.trim();
  if (bucket) body.refillRate = Number(f.refillRate);
  else body.windowAmount = Number(f.windowAmount);
  return body;
}

export default function Policies({ onAuthError }) {
  const policies = usePolling(() => api.listPolicies(), 10000);
  const [form, setForm] = useState(null);       // null = closed
  const [editingId, setEditingId] = useState(null);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);

  if (policies.error && policies.error.status === 401) onAuthError();

  const set = (k, v) => setForm((f) => ({ ...f, [k]: v }));
  const open = (p) => {
    setError('');
    setEditingId(p ? p.id : null);
    setForm(p ? {
      scope: p.scope, plan: p.plan || '', api: p.api || '', tenant: p.tenant || '', algorithm: p.algorithm, capacity: p.capacity,
      refillRate: p.refillPerSecond, timeUnit: 'SECONDS', windowAmount: p.windowSeconds || 1, enabled: p.enabled
    } : { ...EMPTY });
  };

  async function save(e) {
    e.preventDefault();
    setBusy(true);
    setError('');
    try {
      if (editingId) await api.updatePolicy(editingId, toRequest(form));
      else await api.createPolicy(toRequest(form));
      setForm(null);
      setNotice('Saved. Gateways pick the change up within seconds; no restart needed.');
      policies.reload();
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  }

  async function toggle(p) {
    const body = {
      scope: p.scope, plan: p.plan || undefined, api: p.api || undefined, tenant: p.tenant || undefined, algorithm: p.algorithm,
      capacity: p.capacity, timeUnit: 'SECONDS', enabled: !p.enabled,
      ...(BUCKET.includes(p.algorithm) ? { refillRate: p.refillPerSecond } : { windowAmount: p.windowSeconds })
    };
    try {
      await api.updatePolicy(p.id, body);
      policies.reload();
    } catch (err) {
      setNotice('');
      setError(err.message);
    }
  }

  async function remove(p) {
    if (!window.confirm(`Delete policy #${p.id}? Gateways will stop enforcing it.`)) return;
    try {
      await api.deletePolicy(p.id);
      setNotice(`Policy #${p.id} deleted.`);
      policies.reload();
    } catch (err) {
      setError(err.message);
    }
  }

  const bucket = form && BUCKET.includes(form.algorithm);

  return (
    <>
      <header className="page-head">
        <div>
          <h1>Rate-limit policies</h1>
          <p className="muted">A request must pass every applicable policy. Policies are versioned and applied to all gateways without a restart.</p>
        </div>
        <button className="primary" onClick={() => open(null)}>New policy</button>
      </header>

      {notice && <div className="alert ok">{notice}</div>}
      {error && !form && <div className="alert error">{error}</div>}
      {policies.error && !policies.data && <div className="alert error">Could not load policies: {policies.error.message}</div>}

      {form && (
        <form className="card form" onSubmit={save}>
          <h3>{editingId ? `Edit policy #${editingId}` : 'New policy'}</h3>
          <div className="form-grid">
            <label>Scope
              <select value={form.scope} onChange={(e) => set('scope', e.target.value)}>
                {SCOPES.map((s) => <option key={s} value={s}>{s || 'auto (user if plan/api set, else global)'}</option>)}
              </select>
            </label>
            <label>Subscription plan
              <select value={form.plan} onChange={(e) => set('plan', e.target.value)}>
                {PLANS.map((s) => <option key={s} value={s}>{s || 'any plan'}</option>)}
              </select>
            </label>
            <label>API / service name
              <input value={form.api} onChange={(e) => set('api', e.target.value)} placeholder="orders, payments ... (empty = all)" pattern="[a-z0-9-]*" />
            </label>
            <label>Tenant
              <input value={form.tenant} onChange={(e) => set('tenant', e.target.value)} placeholder="empty = all tenants" />
            </label>
            <label>Algorithm
              <select value={form.algorithm} onChange={(e) => set('algorithm', e.target.value)}>
                {ALGORITHMS.map((a) => <option key={a}>{a}</option>)}
              </select>
            </label>
            <label>{bucket ? 'Bucket capacity (burst)' : 'Requests per window'}
              <input type="number" min="1" value={form.capacity} onChange={(e) => set('capacity', e.target.value)} required />
            </label>
            {bucket ? (
              <label>Refill / leak rate
                <input type="number" min="0.001" step="any" value={form.refillRate} onChange={(e) => set('refillRate', e.target.value)} required />
              </label>
            ) : (
              <label>Window length
                <input type="number" min="1" value={form.windowAmount} onChange={(e) => set('windowAmount', e.target.value)} required />
              </label>
            )}
            <label>Time unit
              <select value={form.timeUnit} onChange={(e) => set('timeUnit', e.target.value)}>
                {UNITS.map((u) => <option key={u}>{u}</option>)}
              </select>
            </label>
            <label className="check">
              <input type="checkbox" checked={form.enabled} onChange={(e) => set('enabled', e.target.checked)} /> Enabled
            </label>
          </div>
          {error && <div className="alert error">{error}</div>}
          <div className="actions">
            <button className="primary" disabled={busy}>{busy ? 'Saving...' : 'Save policy'}</button>
            <button type="button" className="ghost" onClick={() => setForm(null)}>Cancel</button>
          </div>
        </form>
      )}

      <section className="card">
        <table>
          <thead>
            <tr><th>#</th><th>Scope</th><th>Plan</th><th>API</th><th>Algorithm</th><th className="num">Capacity</th><th>Rate / window</th><th>Status</th><th>Version</th><th>Updated by</th><th /></tr>
          </thead>
          <tbody>
            {(policies.data || []).map((p) => (
              <tr key={p.id} className={p.enabled ? '' : 'disabled'}>
                <td>{p.id}</td>
                <td>{p.scope}</td>
                <td>{p.plan || 'any'}</td>
                <td>{p.api || 'all'}</td>
                <td><code>{p.algorithm}</code></td>
                <td className="num">{p.capacity.toLocaleString()}</td>
                <td>{describe(p)}</td>
                <td><span className={`pill ${p.enabled ? 'good' : ''}`}>{p.enabled ? 'enabled' : 'disabled'}</span></td>
                <td>{p.version}</td>
                <td>{p.updatedBy}</td>
                <td className="row-actions">
                  <button className="link" onClick={() => open(p)}>Edit</button>
                  <button className="link" onClick={() => toggle(p)}>{p.enabled ? 'Disable' : 'Enable'}</button>
                  <button className="link danger" onClick={() => remove(p)}>Delete</button>
                </td>
              </tr>
            ))}
            {policies.data && policies.data.length === 0 && <tr><td colSpan={11} className="muted">No policies yet.</td></tr>}
          </tbody>
        </table>
      </section>
    </>
  );
}
