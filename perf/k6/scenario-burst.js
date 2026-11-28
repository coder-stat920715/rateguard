import { call, tokens } from './lib.js';

// Sudden burst: calm 50 rps, then a 10-second spike to 3000 rps, then calm again. Shows burst handling (token bucket
// capacity), recovery after the spike, and what the 429 rate does during it.
export const options = {
  scenarios: {
    burst: {
      executor: 'ramping-arrival-rate', startRate: 50, timeUnit: '1s', preAllocatedVUs: 500, maxVUs: 3000,
      stages: [{ target: 50, duration: '30s' }, { target: 3000, duration: '2s' }, { target: 3000, duration: '10s' }, { target: 50, duration: '2s' }, { target: 50, duration: '30s' }]
    }
  },
  thresholds: { server_errors: ['rate<0.001'] }
};

export default function () {
  call(tokens[Math.floor(Math.random() * tokens.length)]);
}
