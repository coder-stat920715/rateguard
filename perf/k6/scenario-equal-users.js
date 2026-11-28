import { call, tokens } from './lib.js';

// 50 users, identical steady traffic (20 requests/s each). Every user should see the same rejection rate.
export const options = {
  scenarios: Object.fromEntries(Array.from({ length: 50 }, (_, i) => [`u${i}`, {
    executor: 'constant-arrival-rate', rate: 20, timeUnit: '1s', duration: '90s', preAllocatedVUs: 5, maxVUs: 20, exec: 'user', env: { IDX: String(i) }
  }])),
  thresholds: { server_errors: ['rate<0.001'] }
};

export function user() {
  call(tokens[Number(__ENV.IDX) % tokens.length], `u${__ENV.IDX}`);
}
