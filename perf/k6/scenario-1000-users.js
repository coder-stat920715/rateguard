import { sleep } from 'k6';
import { call, tokens } from './lib.js';

// 1000 concurrent users (needs >= 1000 tokens in tokens.json).
export const options = {
  scenarios: { users: { executor: 'ramping-vus', startVUs: 0, stages: [{ duration: '30s', target: 1000 }, { duration: '2m', target: 1000 }, { duration: '15s', target: 0 }] } },
  thresholds: { server_errors: ['rate<0.001'], http_req_duration: ['p(95)<500', 'p(99)<1000'] }
};

export default function () {
  call(tokens[(__VU - 1) % tokens.length]);
  sleep(0.2);
}
