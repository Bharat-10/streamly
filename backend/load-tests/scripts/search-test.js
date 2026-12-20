// Search quality + load test for Elasticsearch-backed search.
// 1) setup(): runs 200 username searches that each contain one typo, and counts how often the
//    intended user is in the top 10 results (typo recall).
// 2) default: 50 users run random typo searches on users and posts for 30 s (latency).
// Run (from load-tests): k6 run scripts/search-test.js   (prepare.js must have been run once)
import http from 'k6/http';
import { check } from 'k6';
import { Trend, Counter, Rate } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const cases = JSON.parse(open('../data/typo-cases.json'));
const postQueries = JSON.parse(open('../data/post-typo-queries.json'));

const userSearch = new Trend('user_search_duration', true);
const postSearch = new Trend('post_search_duration', true);
const searches = new Counter('searches');
const searchFailed = new Rate('search_failed');

export const options = {
  vus: 50,
  duration: '30s',
  setupTimeout: '120s',
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const login = http.post(`${BASE}/api/auth/login`,
    JSON.stringify({ email: 'loadtester@streamly.dev', password: 'loadtest123' }),
    { headers: { 'Content-Type': 'application/json' } });
  if (login.status !== 200) throw new Error(`login failed: HTTP ${login.status}. Run prepare.js first.`);
  const token = login.json('accessToken');
  const auth = { headers: { Authorization: `Bearer ${token}` } };

  let hits = 0;
  const byType = {};
  for (const c of cases) {
    const res = http.get(`${BASE}/api/search/users?q=${encodeURIComponent(c.query)}&size=10`, auth);
    const found = res.status === 200 && res.json('users').some((u) => u.username === c.expected);
    if (found) hits++;
    byType[c.typo] = byType[c.typo] || { hits: 0, total: 0 };
    byType[c.typo].total++;
    if (found) byType[c.typo].hits++;
  }
  return { token, hits, total: cases.length, byType };
}

export default function (data) {
  const auth = { headers: { Authorization: `Bearer ${data.token}` } };
  let res;
  if (Math.random() < 0.5) {
    const c = cases[Math.floor(Math.random() * cases.length)];
    res = http.get(`${BASE}/api/search/users?q=${encodeURIComponent(c.query)}&size=10`, auth);
    userSearch.add(res.timings.duration);
  } else {
    const q = postQueries[Math.floor(Math.random() * postQueries.length)];
    res = http.get(`${BASE}/api/search/posts?q=${encodeURIComponent(q)}&size=10`, auth);
    postSearch.add(res.timings.duration);
  }
  searches.add(1);
  searchFailed.add(!check(res, { 'status 200': (r) => r.status === 200 }));
}

export function handleSummary(data) {
  const s = data.setup_data;
  const u = data.metrics.user_search_duration.values;
  const p = data.metrics.post_search_duration.values;
  const n = data.metrics.searches.values.count;
  const rps = data.metrics.searches.values.rate;
  const f = (x) => x.toFixed(2);
  const types = Object.entries(s.byType).map(([t, v]) => `${t} ${v.hits}/${v.total}`).join(', ');
  const text = `
TYPO RECALL (200 username searches, each with one typo)
  Elasticsearch found the intended user in the top 10: ${s.hits}/${s.total} (${(100 * s.hits / s.total).toFixed(1)}%)
  by typo type: ${types}

SEARCH LOAD (50 concurrent users, 30 s, 40,000 posts / 2,000 users indexed)
  searches : ${n}  (${rps.toFixed(0)} req/s), failed ${(100 * data.metrics.search_failed.values.rate).toFixed(2)}%
  users    : avg=${f(u.avg)} ms  p95=${f(u['p(95)'])} ms  p99=${f(u['p(99)'])} ms
  posts    : avg=${f(p.avg)} ms  p95=${f(p['p(95)'])} ms  p99=${f(p['p(99)'])} ms
`;
  return { stdout: text };
}
