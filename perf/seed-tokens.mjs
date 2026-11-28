// Creates N load-test users through the gateway and writes their access tokens to tokens.json (for k6).
// Usage: node seed-tokens.mjs [count=200] [baseUrl=http://localhost:8080]
// Registration is rate limited per IP (auth policy), so run perf/prepare.sh first and perf/restore.sh afterwards.
import { writeFileSync } from 'node:fs';

const count = Number(process.argv[2] || 200);
const base = process.argv[3] || 'http://localhost:8080';
const password = 'load-test-password-123';
const tokens = [];

async function one(i) {
  const email = `load-${i}@example.test`;
  const body = JSON.stringify({ email, password });
  const headers = { 'Content-Type': 'application/json' };
  const reg = await fetch(`${base}/auth/register`, { method: 'POST', headers, body });
  if (![201, 409].includes(reg.status)) throw new Error(`register ${email}: ${reg.status}`);
  const login = await fetch(`${base}/auth/login`, { method: 'POST', headers, body });
  if (!login.ok) throw new Error(`login ${email}: ${login.status}`);
  tokens[i] = (await login.json()).accessToken;
}

const concurrency = 10;
let next = 0;
await Promise.all(Array.from({ length: concurrency }, async () => {
  while (next < count) {
    const i = next++;
    await one(i);
    if ((i + 1) % 50 === 0) console.log(`${i + 1}/${count}`);
  }
}));
writeFileSync(new URL('./k6/tokens.json', import.meta.url), JSON.stringify(tokens));
console.log(`wrote ${tokens.length} tokens to perf/k6/tokens.json (valid for 15 minutes)`);
