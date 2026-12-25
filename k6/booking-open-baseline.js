// 예약 오픈 순간 부하 측정. 5주차 "적용 전" 숫자(docs/lock-comparison.md)는 대기열 단계가 없던 커밋 02098c0의 이 파일로 쟀다.
//
// 상황: 인기 슬롯 하나(정원 20)에 VUS명이 동시에 몰린다. 각자 슬롯 목록을 보고 → 대기열에서 기다리고 → 2명 예약을 시도한다.
// 주의: 매달 마지막 날 23:55~24:00(KST)에는 오픈 직전이라 입장이 멈춘다. 그 시간은 피해서 실행한다
// 실행 (앱은 docker compose로 띄운 상태):
//   docker run --rm --network proj_default -v "${PWD}/k6:/scripts" grafana/k6 run -e VUS=300 /scripts/booking-open-baseline.js
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://app:8080';
const VUS = Number(__ENV.VUS || 300);
const RUN = Date.now(); // 실행마다 이메일이 겹치지 않게

export const options = {
    setupTimeout: '10m',
    // 합격 기준이 아니라, 측정 구간 요청(목록·예약)만 따로 집계해서 보여주려는 용도 (setup의 가입·로그인 제외)
    thresholds: {
        'http_req_duration{name:reserve}': ['p(95)>=0'],
        'http_req_duration{name:slots}': ['p(95)>=0'],
        'http_req_duration{name:queue}': ['p(95)>=0'],
    },
    summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
    scenarios: {
        booking_open: {
            executor: 'per-vu-iterations', // 모든 VU가 한 번에 출발해서 1번씩 = "오픈 순간 몰림"
            vus: VUS,
            iterations: 1,
            maxDuration: '3m',
        },
    },
};

const booked = new Counter('reservation_booked');       // 201
const slotFull = new Counter('reservation_slot_full');  // 409 (정상 거절)
const failed = new Counter('reservation_failed');       // 그 밖의 응답 (5xx, 타임아웃 등)

const queueWait = new Trend('queue_wait', true);        // 줄을 선 뒤 입장할 때까지

const json = { 'Content-Type': 'application/json' };

// CSRF: 서버가 XSRF-TOKEN 쿠키로 준 값을 X-XSRF-TOKEN 헤더로 돌려보낸다 (SecurityConfig: csrf.spa()).
// 토큰 없이 POST 하면 403과 함께 새 토큰 쿠키를 받는다
function fetchCsrfToken() {
    const res = http.post(`${BASE}/api/v1/sessions`, '{}', { headers: json });
    const cookie = res.cookies['XSRF-TOKEN'];
    if (!cookie || !cookie[0].value) throw new Error(`CSRF 토큰을 못 받음: ${res.status} ${res.body}`);
    return cookie[0].value;
}

// 요청마다 빈 쿠키 저장소를 쓴다. k6는 받은 쿠키를 VU별로 저장해 다음 요청에 자동으로 붙이는데,
// 그러면 setup의 동시 로그인 50개가 같은 SESSION을 들고 가서 서로 세션 ID를 바꾸다 500이 난다 (5주차 발견)
function params(csrf, session) {
    const cookies = { 'XSRF-TOKEN': csrf };
    if (session) cookies.SESSION = session;
    return { headers: { ...json, 'X-XSRF-TOKEN': csrf }, cookies, jar: new http.CookieJar() };
}

function signUpRequest(csrf, email, role) {
    const body = { email, password: 'password1234', name: role === 'OWNER' ? '사장님' : '손님', phone: '010-1234-5678', role };
    return ['POST', `${BASE}/api/v1/members`, JSON.stringify(body), params(csrf)];
}

function loginRequest(csrf, email) {
    return ['POST', `${BASE}/api/v1/sessions`, JSON.stringify({ email, password: 'password1234' }), params(csrf)];
}

function sessionOf(res) {
    const c = res.cookies.SESSION;
    if (res.status !== 200 || !c) throw new Error(`로그인 실패: ${res.status} ${res.body}`);
    return c[0].value;
}

function kstDate(daysFromToday) {
    const d = new Date(Date.now() + 9 * 3600 * 1000 + daysFromToday * 86400 * 1000);
    return d.toISOString().slice(0, 10);
}

export function setup() {
    const csrf = fetchCsrfToken();

    // 사장님 → 가게 → 내일 슬롯 생성
    const ownerEmail = `owner-${RUN}@k6.test`;
    http.request(...signUpRequest(csrf, ownerEmail, 'OWNER'));
    const owner = sessionOf(http.request(...loginRequest(csrf, ownerEmail)));

    const store = http.post(`${BASE}/api/v1/stores`, JSON.stringify({
        name: '합정 국밥', address: '서울 마포구 합정동', phone: '02-000-0000',
        openTime: '11:00', closeTime: '22:00', slotIntervalMinutes: 60,
        defaultCapacity: 20, maxPartySize: 6, depositPerPerson: 5000,
        bookingOpenDay: 1, bookingOpenTime: '00:00',
    }), params(csrf, owner));
    if (store.status !== 201) throw new Error(`가게 생성 실패: ${store.status} ${store.body}`);
    const storeId = store.json('id');

    const date = kstDate(1);
    const slots = http.post(`${BASE}/api/v1/stores/${storeId}/slots`, JSON.stringify({ from: date, to: date }), params(csrf, owner));
    if (slots.status !== 201) throw new Error(`슬롯 생성 실패: ${slots.status} ${slots.body}`);
    const list = http.get(`${BASE}/api/v1/stores/${storeId}/slots?date=${date}`).json();
    const hotSlot = list.find((s) => s.startTime.startsWith('18:00'));

    // 손님 VUS명: 가입·로그인을 50명씩 묶어서 동시에 (BCrypt가 느려서 한 명씩이면 오래 걸림)
    const sessions = [];
    for (let from = 0; from < VUS; from += 50) {
        const emails = [...Array(Math.min(50, VUS - from)).keys()].map((i) => `c${from + i}-${RUN}@k6.test`);
        http.batch(emails.map((e) => signUpRequest(csrf, e, 'CUSTOMER')));
        http.batch(emails.map((e) => loginRequest(csrf, e))).forEach((res) => sessions.push(sessionOf(res)));
    }
    return { csrf, storeId, date, slotId: hotSlot.id, sessions };
}

// 여기부터 측정 구간: 오픈 순간 손님 한 명의 행동
export default function (data) {
    const session = data.sessions[__VU - 1];

    http.get(`${BASE}/api/v1/stores/${data.storeId}/slots?date=${data.date}`, { tags: { name: 'slots' } });

    const queuedAt = Date.now();
    let ticket = http.post(`${BASE}/api/v1/stores/${data.storeId}/queue-tickets`, null,
        { ...params(data.csrf, session), tags: { name: 'queue' } });
    while (ticket.status < 300 && ticket.json('status') === 'WAITING') {
        sleep(1);
        ticket = http.get(`${BASE}/api/v1/queue-tickets/${ticket.json('id')}`,
            { ...params(data.csrf, session), tags: { name: 'queue' } });
    }
    queueWait.add(Date.now() - queuedAt);

    const res = http.post(`${BASE}/api/v1/reservations`,
        JSON.stringify({ slotId: data.slotId, partySize: 2 }),
        { ...params(data.csrf, session), tags: { name: 'reserve' } });

    if (res.status === 201) booked.add(1);
    else if (res.status === 409) slotFull.add(1);
    else failed.add(1);
    check(res, { '예약 응답이 201 또는 409': (r) => r.status === 201 || r.status === 409 });
}
