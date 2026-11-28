import { sleep } from 'k6';
import { call, tokens } from './lib.js';

// 100 concurrent users, each on their own token and well inside the BASIC limit.
export const options = {
  scenarios: { users: { executor: 'constant-vus', vus: 100, duration: '2m' } },
  thresholds: { http_req_failed: ['rate<0.01'], server_errors: ['rate<0.001'], http_req_duration: ['p(95)<250', 'p(99)<500'] }
};

export default function () {
  call(tokens[(__VU - 1) % tokens.length]);
  sleep(0.1);
}
