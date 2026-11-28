import React, { useState } from 'react';
import { claims, getToken, setToken } from './api.js';
import Login from './components/Login.jsx';
import Dashboard from './components/Dashboard.jsx';
import Policies from './components/Policies.jsx';

const NAV = [
  { id: 'dashboard', label: 'Traffic dashboard' },
  { id: 'policies', label: 'Rate-limit policies' }
];

export default function App() {
  const [token, setTokenState] = useState(getToken());
  const [page, setPage] = useState('dashboard');

  const signIn = (t) => {
    setToken(t);
    setTokenState(t);
  };
  const signOut = () => {
    setToken(null);
    setTokenState(null);
  };

  if (!token) return <Login onLogin={signIn} />;
  const user = claims(token);

  return (
    <div className="shell">
      <aside className="sidebar">
        <div className="brand">
          <span className="brand-mark">RG</span>
          <div>
            <strong>RateGuard</strong>
            <small>Rate limiting console</small>
          </div>
        </div>
        <nav>
          {NAV.map((n) => (
            <button key={n.id} className={page === n.id ? 'nav active' : 'nav'} onClick={() => setPage(n.id)}>
              {n.label}
            </button>
          ))}
        </nav>
        <div className="sidebar-foot">
          <div className="user-chip">
            <span>{(user.plan || 'ADMIN').toString()}</span>
            <small>{(user.roles || []).join(', ')}</small>
          </div>
          <button className="ghost" onClick={signOut}>Sign out</button>
        </div>
      </aside>
      <main className="content">{page === 'dashboard' ? <Dashboard onAuthError={signOut} /> : <Policies onAuthError={signOut} />}</main>
    </div>
  );
}
