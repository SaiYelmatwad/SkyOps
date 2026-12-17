// Run: k6 run loadtest/k6-gates.js        (backend on :8080)
// Baseline: restart backend with SKYOPS_CACHE_ENABLED=false and run again, compare p50/p99.
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const created = new Counter('assignments_created');
const conflicts = new Counter('assignments_conflict');

export const options = {
  scenarios: {
    reads: { executor: 'constant-vus', vus: 500, duration: '45s', exec: 'reads' },
    contention: { executor: 'per-vu-iterations', vus: 100, iterations: 1, exec: 'contention', startTime: '10s' },
  },
  thresholds: {
    'http_req_duration{scenario:reads}': ['p(99)<200'],
    assignments_created: ['count==1'],            // 100 racers, same gate+slot: exactly one winner
    assignments_conflict: ['count==99'],
  },
};

// Unique slot per run so the test can be repeated without cleaning the DB
export function setup() {
  const start = Date.now() + 400 * 86400000 + Math.floor(Math.random() * 100000) * 3600000;
  return { start: new Date(start).toISOString(), end: new Date(start + 3600000).toISOString() };
}

export function reads() {
  const gate = 1 + Math.floor(Math.random() * 20);
  const res = http.get(`${BASE}/api/v1/gates/${gate}/schedule`);
  check(res, { 'status 200': (r) => r.status === 200 });
}

export function contention(slot) {
  const res = http.post(`${BASE}/api/v1/assignments`,
    JSON.stringify({ gateId: 1, flightNumber: `SK${__VU}`, startTime: slot.start, endTime: slot.end }),
    { headers: { 'Content-Type': 'application/json', 'Idempotency-Key': `k6-${__VU}-${slot.start}` } });
  if (res.status === 201) created.add(1);
  else if (res.status === 409) conflicts.add(1);
}
