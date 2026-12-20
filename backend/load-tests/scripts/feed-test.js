// k6 load test for the home feed: GET /api/posts?page=N&size=20 as the `loadtester` user.
// Run scripts/prepare.js once first. Run (from load-tests): k6 run scripts/feed-test.js
import http from 'k6/http';
import { check } from 'k6';
import { Trend, Counter, Rate } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const feedDuration = new Trend('feed_duration', true);
const feedRequests = new Counter('feed_requests');
const feedFailed = new Rate('feed_failed');

export const options = {
  vus: 50,
  duration: '30s',
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const login = http.post(`${BASE}/api/auth/login`,
    JSON.stringify({ email: 'loadtester@streamly.dev', password: 'loadtest123' }),
    { headers: { 'Content-Type': 'application/json' } });
  if (login.status !== 200) throw new Error(`login failed: HTTP ${login.status}. Did you run prepare.js?`);
  return { token: login.json('accessToken') };
}

export default function (data) {
  const page = Math.floor(Math.random() * 5); // first 5 pages of the feed
  const res = http.get(`${BASE}/api/posts?page=${page}&size=20`,
    { headers: { Authorization: `Bearer ${data.token}` } });
  const ok = check(res, {
    'status 200': (r) => r.status === 200,
    'full page of 20 posts': (r) => r.status === 200 && r.json('posts').length === 20,
  });
  feedDuration.add(res.timings.duration);
  feedRequests.add(1);
  feedFailed.add(!ok);
}

export function handleSummary(data) {
  const d = data.metrics.feed_duration.values;
  const n = data.metrics.feed_requests.values.count;
  const rps = data.metrics.feed_requests.values.rate;
  const failed = data.metrics.feed_failed.values.rate;
  const f = (x) => x.toFixed(2);
  const text = `
FEED RESULTS (50 concurrent users, 30 s, 20 posts per page)
  requests : ${n}  (${rps.toFixed(0)} req/s)
  failed   : ${(failed * 100).toFixed(2)}%
  latency  : avg=${f(d.avg)} ms  med=${f(d.med)} ms  p95=${f(d['p(95)'])} ms  p99=${f(d['p(99)'])} ms  max=${f(d.max)} ms
`;
  return {
    stdout: text,
    'last-feed-summary.json': JSON.stringify({ requests: n, rps, failed, avg: d.avg, p95: d['p(95)'], p99: d['p(99)'] }),
  };
}
