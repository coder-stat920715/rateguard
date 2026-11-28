import React, { useState } from 'react';
import { api, claims } from '../api.js';

export default function Login({ onLogin }) {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function submit(e) {
    e.preventDefault();
    setBusy(true);
    setError('');
    try {
      const res = await api.login(email, password);
      const roles = claims(res.accessToken).roles || [];
      if (!roles.includes('ADMIN')) {
        setError('This console is for administrators. Your account has no ADMIN role.');
      } else {
        onLogin(res.accessToken);
      }
    } catch (err) {
      setError(err.status === 429 ? `Too many attempts. Try again in ${err.retryAfter || 60} seconds.` : err.message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="login-wrap">
      <form className="login-card" onSubmit={submit}>
        <div className="brand dark">
          <span className="brand-mark">RG</span>
          <div>
            <strong>RateGuard</strong>
            <small>Rate limiting console</small>
          </div>
        </div>
        <label>Email
          <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="username" required />
        </label>
        <label>Password
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" required />
        </label>
        {error && <div className="alert error">{error}</div>}
        <button className="primary" disabled={busy}>{busy ? 'Signing in...' : 'Sign in'}</button>
      </form>
    </div>
  );
}
