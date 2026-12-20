// One-time setup for the feed load test: creates the `loadtester` account and makes it
// follow 50 seeded users. Safe to run more than once.
// Run (from load-tests): k6 run scripts/prepare.js
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const seeded = JSON.parse(open('../data/seed-usernames.json'));
const JSON_HEADERS = { headers: { 'Content-Type': 'application/json' } };

export const options = { vus: 1, iterations: 1 };

export default function () {
  const signup = http.post(`${BASE}/api/auth/signup`,
    JSON.stringify({ email: 'loadtester@streamly.dev', username: 'loadtester', password: 'loadtest123' }), JSON_HEADERS);
  console.log(`signup: HTTP ${signup.status} (an "already exists" error is fine on re-runs)`);

  const login = http.post(`${BASE}/api/auth/login`,
    JSON.stringify({ email: 'loadtester@streamly.dev', password: 'loadtest123' }), JSON_HEADERS);
  check(login, { 'login ok': (r) => r.status === 200 });
  const auth = { headers: { Authorization: `Bearer ${login.json('accessToken')}` } };

  let followed = 0;
  for (const username of seeded.slice(0, 50)) {
    if (http.post(`${BASE}/api/users/${username}/follow`, null, auth).status === 200) followed++;
  }
  console.log(`loadtester now follows ${followed}/50 seeded users`);
}
