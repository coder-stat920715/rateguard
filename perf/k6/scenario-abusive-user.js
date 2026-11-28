import { sleep } from 'k6';
import { call, tokens } from './lib.js';

// One abusive user floods while 20 normal users send a few requests per second.
// Expectation: the abuser is mostly rejected (429); normal users are NOT: that is per-user isolation.
export const options = {
  scenarios: {
    abuser: { executor: 'constant-arrival-rate', rate: 800, timeUnit: '1s', duration: '90s', preAllocatedVUs: 200, maxVUs: 800, exec: 'abuse' },
    normal: { executor: 'constant-vus', vus: 20, duration: '90s', exec: 'normal' }
  },
  thresholds: {
    'http_req_failed{who:normal}': ['rate<0.01'],
    'http_req_duration{who:normal}': ['p(95)<300'],
    server_errors: ['rate<0.001']
  }
};

export function abuse() {
  call(tokens[0], 'abuser');
}

export function normal() {
  call(tokens[1 + ((__VU - 1) % (tokens.length - 1))], 'normal');
  sleep(0.25);
}
