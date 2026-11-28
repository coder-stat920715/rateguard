import React, { useState } from 'react';
import { Area, AreaChart, Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { api } from '../api.js';
import { usePolling } from '../hooks.js';

const GREEN = '#16a34a';
const RED = '#dc2626';
const AMBER = '#d97706';

const fmt = (n) => (n ?? 0).toLocaleString();
const clock = (ms) => new Date(ms).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });

function toRows(map) {
  return Object.entries(map || {}).map(([name, v]) => ({ name, allowed: v.allowed, rejected: v.rejected }));
}

function Card({ label, value, tone, hint }) {
  return (
    <div className={`card stat ${tone || ''}`}>
      <span className="stat-label">{label}</span>
      <span className="stat-value">{value}</span>
      {hint && <span className="stat-hint">{hint}</span>}
    </div>
  );
}

function StackedBars({ title, rows }) {
  return (
    <div className="card">
      <h3>{title}</h3>
      {rows.length === 0 ? <p className="muted">No traffic in this window.</p> : (
        <ResponsiveContainer width="100%" height={240}>
          <BarChart data={rows}>
            <CartesianGrid strokeDasharray="3 3" vertical={false} />
            <XAxis dataKey="name" tick={{ fontSize: 12 }} />
            <YAxis tick={{ fontSize: 12 }} />
            <Tooltip />
            <Legend />
            <Bar dataKey="allowed" stackId="a" fill={GREEN} name="Allowed" />
            <Bar dataKey="rejected" stackId="a" fill={RED} name="Rejected" />
          </BarChart>
        </ResponsiveContainer>
      )}
    </div>
  );
}

export default function Dashboard({ onAuthError }) {
  const [minutes, setMinutes] = useState(60);
  const summary = usePolling(() => api.summary(minutes), 5000, [minutes]);
  const redis = usePolling(() => api.redisHealth(), 5000);
  const alerts = usePolling(() => api.alerts(), 10000);

  const failure = [summary.error, redis.error, alerts.error].find((e) => e && e.status === 401);
  if (failure) onAuthError();

  const s = summary.data;
  const total = s ? s.allowed + s.rejected : 0;
  const series = (s?.series || []).map((p) => ({ time: clock(p.minute), Allowed: p.allowed, Rejected: p.rejected }));
  const health = redis.data;

  return (
    <>
      <header className="page-head">
        <div>
          <h1>Traffic dashboard</h1>
          <p className="muted">Live view of rate-limiting decisions across all gateway instances.</p>
        </div>
        <select value={minutes} onChange={(e) => setMinutes(Number(e.target.value))}>
          <option value={15}>Last 15 minutes</option>
          <option value={60}>Last hour</option>
          <option value={240}>Last 4 hours</option>
        </select>
      </header>

      {summary.error && !summary.data && <div className="alert error">Could not load statistics: {summary.error.message}</div>}

      <section className="grid stats">
        <Card label="Total API requests" value={fmt(total)} />
        <Card label="Allowed" value={fmt(s?.allowed)} tone="good" />
        <Card label="Rejected (429)" value={fmt(s?.rejected)} tone="bad" />
        <Card label="Rate limit exceeded" value={`${(s?.rejectedPercent ?? 0).toFixed(2)}%`} tone={(s?.rejectedPercent ?? 0) > 20 ? 'bad' : ''} />
        <Card label="Active users (5 min)" value={fmt(s?.activeUsers)} hint="distinct, pseudonymised" />
        <Card label="Decided by failure policy" value={fmt(s?.degraded)} tone={(s?.degraded ?? 0) > 0 ? 'warn' : ''} hint="Redis unavailable" />
        <Card label="Redis health" value={health?.status || 'UNKNOWN'} tone={health?.status === 'UP' ? 'good' : health?.status === 'DEGRADED' ? 'bad' : ''} />
      </section>

      <section className="card">
        <h3>API traffic: allowed vs rejected per minute</h3>
        <ResponsiveContainer width="100%" height={280}>
          <AreaChart data={series}>
            <CartesianGrid strokeDasharray="3 3" vertical={false} />
            <XAxis dataKey="time" tick={{ fontSize: 12 }} minTickGap={32} />
            <YAxis tick={{ fontSize: 12 }} />
            <Tooltip />
            <Legend />
            <Area type="monotone" dataKey="Allowed" stackId="1" stroke={GREEN} fill={GREEN} fillOpacity={0.25} />
            <Area type="monotone" dataKey="Rejected" stackId="1" stroke={RED} fill={RED} fillOpacity={0.35} />
          </AreaChart>
        </ResponsiveContainer>
      </section>

      <section className="grid two">
        <StackedBars title="Requests by subscription tier" rows={toRows(s?.byPlan)} />
        <StackedBars title="Requests by algorithm" rows={toRows(s?.byAlgorithm)} />
      </section>

      <section className="grid two">
        <StackedBars title="Requests by API" rows={toRows(s?.byApi)} />
        <div className="card">
          <h3>Top APIs receiving rejected requests</h3>
          <table>
            <thead><tr><th>API</th><th className="num">Rejected</th></tr></thead>
            <tbody>
              {(s?.topRejectedApis || []).map((r) => (
                <tr key={r.name}><td>{r.name}</td><td className="num">{fmt(r.count)}</td></tr>
              ))}
              {(s?.topRejectedApis || []).length === 0 && <tr><td colSpan={2} className="muted">Nothing rejected.</td></tr>}
            </tbody>
          </table>
          <h3 className="spaced">Heaviest offenders</h3>
          <table>
            <thead><tr><th>Subject (hash)</th><th className="num">Rejections</th></tr></thead>
            <tbody>
              {(s?.topOffenders || []).map((r) => (
                <tr key={r.name}><td><code>{r.name}</code></td><td className="num">{fmt(r.count)}</td></tr>
              ))}
              {(s?.topOffenders || []).length === 0 && <tr><td colSpan={2} className="muted">No offenders.</td></tr>}
            </tbody>
          </table>
        </div>
      </section>

      <section className="grid two">
        <div className="card">
          <h3>Redis / limiter health per gateway</h3>
          <table>
            <thead><tr><th>Gateway</th><th>Redis circuit</th><th>Last report</th></tr></thead>
            <tbody>
              {(health?.gateways || []).map((g) => (
                <tr key={g.gatewayId}>
                  <td><code>{g.gatewayId}</code></td>
                  <td><span className={`pill ${g.redisCircuit === 'CLOSED' ? 'good' : 'bad'}`}>{g.redisCircuit}</span></td>
                  <td>{g.stale ? <span className="pill warn">stale</span> : clock(g.lastSeenMillis)}</td>
                </tr>
              ))}
              {(health?.gateways || []).length === 0 && <tr><td colSpan={3} className="muted">No gateway has reported yet.</td></tr>}
            </tbody>
          </table>
        </div>
        <div className="card">
          <h3>Security alerts</h3>
          <ul className="alerts">
            {(alerts.data || []).map((a) => (
              <li key={a.eventId}>
                <span className={`pill ${a.type === 'REPEATED_ABUSE' ? 'bad' : 'warn'}`}>{a.type.replace('_', ' ')}</span>
                <span>subject <code>{a.subject}</code> on <b>{a.api}</b> ({a.count})</span>
                <small>{new Date(a.timestamp).toLocaleTimeString()}</small>
              </li>
            ))}
            {(alerts.data || []).length === 0 && <li className="muted">No alerts.</li>}
          </ul>
        </div>
      </section>
      <footer className="muted foot">Statistics are rolling in-memory aggregates built from gateway events; Grafana holds long-term history.</footer>
    </>
  );
}
