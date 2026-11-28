import { call, tokens } from './lib.js';

// TARGET, not a claim: 10,000 requests/second. Whether it is reached depends entirely on the machine running the stack
// and the load generator. Compare "iterations/s" and the dropped_iterations metric in the k6 summary with the target.
// Note the default GLOBAL policy is exactly 10,000/s, so raise it first (see perf/README.md) or expect 429s.
export const options = {
  scenarios: {
    target: { executor: 'constant-arrival-rate', rate: 10000, timeUnit: '1s', duration: '2m', preAllocatedVUs: 2000, maxVUs: 6000 }
  },
  thresholds: { server_errors: ['rate<0.01'], http_req_duration: ['p(95)<500'] }
};

export default function () {
  call(tokens[Math.floor(Math.random() * tokens.length)]);
}
