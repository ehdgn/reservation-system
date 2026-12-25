// 예약 오픈 정각에 손님이 몰리는 상황. 인기 시간대 하나(정원 20명)를 VUS명이 2명씩 노린다. 실행은 k6/run.sh
//
// QUEUE=on   오픈 전부터 줄을 서고, 화면과 같은 간격으로 순번을 확인하다가 차례가 되면 예약한다
// QUEUE=off  대기열이 없을 때를 흉내 낸다. 입장권을 미리 받아 두고 정각에 모두 한꺼번에 예약한다 (서버 코드는 같다)
//
// 동시에, 다른 가게를 구경하는 손님이 초당 20번 화면을 연다. 몰림이 나머지 손님에게 주는 피해를 잰다
import http from 'k6/http';
import { sleep } from 'k6';
import exec from 'k6/execution';
import { SharedArray } from 'k6/data';
import { Counter, Trend } from 'k6/metrics';

const BASE = 'http://app:8080';
const VUS = Number(__ENV.VUS || 1000);
const QUEUE = __ENV.QUEUE !== 'off';
const STORES = Number(__ENV.STORES || 1); // 같은 시각에 열리는 인기 가게 수. 손님은 고르게 나뉜다
const STAY = Number(__ENV.STAY || 60);    // 이용 시간(분). 예약 간격(60분)보다 길면 시간대끼리 자리가 겹친다
const TIMES = Number(__ENV.TIMES || 1);   // 노리는 시간대 수. 18:00, 19:00, ... 에 고르게 나뉜다
const ARRIVE = 20;    // 오픈 전 이 시간(초) 동안 나눠서 들어온다
const LEAD = 25;      // setup이 끝나고 오픈까지
const SPIKE = 10;     // 오픈 뒤 이 시간(초) 동안의 구경 손님만 따로 센다

const users = new SharedArray('users', () => [JSON.parse(open('./results/users.json'))])[0];

const trend = (name) => new Trend(name, true);
const reserveTime = trend('reserve_time');       // 예약 요청 하나의 응답 시간
const answerTime = trend('answer_after_open');   // 오픈부터 "예약됨" 또는 "마감"을 들을 때까지
const browseTime = trend('browse_in_spike');     // 몰리는 동안 구경하는 손님의 화면
const calmTime = trend('browse_before');         // 몰리기 전 구경하는 손님의 화면
const booked = new Counter('booked');
const full = new Counter('full');
const broken = new Counter('broken');            // 5xx, 타임아웃, 예상 밖 응답
const polls = new Counter('polls');

export const options = {
    setupTimeout: '1m',
    summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
    scenarios: {
        buyers: { executor: 'per-vu-iterations', exec: 'buy', vus: VUS, iterations: 1, maxDuration: '4m' },
        browsers: { executor: 'constant-arrival-rate', exec: 'browse', rate: 20, timeUnit: '1s', duration: `${LEAD + SPIKE}s`, preAllocatedVUs: 50, maxVUs: 400 },
    },
};

function auth(session) {
    return {
        headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': users.csrf },
        cookies: { 'XSRF-TOKEN': users.csrf, SESSION: session }, jar: new http.CookieJar(),
    };
}

const kst = (ms) => new Date(ms + 9 * 3600 * 1000).toISOString();

function createStore(name, openTime, date) {
    const store = http.post(`${BASE}/api/v1/stores`, JSON.stringify({
        name, address: '서울 마포구 합정동', phone: '02-000-0000', openTime: '11:00', closeTime: '22:00', slotIntervalMinutes: 60, stayMinutes: STAY,
        defaultCapacity: 20, maxPartySize: 6, depositPerPerson: 5000, bookingOpenDay: Number(kst(Date.now()).slice(8, 10)), bookingOpenTime: openTime,
    }), auth(users.owner));
    if (store.status !== 201) throw new Error(`가게 생성 실패: ${store.status} ${store.body}`);
    const id = store.json('id');
    const slots = http.post(`${BASE}/api/v1/stores/${id}/slots`, JSON.stringify({ from: date, to: date }), auth(users.owner));
    if (slots.status !== 201) throw new Error(`시간대 생성 실패: ${slots.status} ${slots.body}`);
    return id;
}

export function setup() {
    const openAt = Math.ceil(Date.now() / 1000) * 1000 + LEAD * 1000;
    const [year, month, day] = kst(openAt).slice(0, 10).split('-').map(Number);
    if (day > 28) throw new Error('예약 여는 날은 28일까지라 29~31일에는 오늘 열리는 가게를 만들 수 없습니다');
    const date = new Date(Date.UTC(year, month, 15)).toISOString().slice(0, 10); // 오늘 다음 달 예약이 모두 열린다. 그중 15일을 노린다
    // 대기열이 없는 경우는 이미 열린 가게로 만들어 입장권을 미리 받게 하고, 손님이 정각을 맞춘다
    const quietId = createStore('서촌 비빔밥', '00:00:00', date);
    const hot = [...Array(STORES)].map(() => {
        const storeId = createStore('합정 국밥', QUEUE ? kst(openAt).slice(11, 19) : '00:00:00', date);
        const slots = http.get(`${BASE}/api/v1/stores/${storeId}/slots?date=${date}`).json().filter((s) => s.startTime >= '18:00');
        return { storeId, slotIds: slots.slice(0, TIMES).map((s) => s.id) };
    });
    return { openAt, date, hot, quietId };
}

export function buy(data) {
    const session = users.customers[exec.scenario.iterationInTest];
    const turn = exec.scenario.iterationInTest;
    const { storeId, slotIds } = data.hot[turn % STORES];
    const slotId = slotIds[Math.floor(turn / STORES) % slotIds.length];
    sleep(Math.random() * ARRIVE);

    let ticket = http.post(`${BASE}/api/v1/stores/${storeId}/queue-tickets`, null, auth(session));
    while (ticket.status < 300 && ticket.json('status') === 'WAITING') {
        sleep(ticket.json('ahead') > 200 ? 5 : 2); // booking.js와 같은 간격
        ticket = http.get(`${BASE}/api/v1/queue-tickets/${ticket.json('id')}`, auth(session));
        polls.add(1);
    }
    if (ticket.status >= 300) { broken.add(1); console.error(`줄 서기 실패 ${ticket.status} ${String(ticket.body).slice(0, 200)}`); return; }
    if (!QUEUE) sleep(Math.max(0, (data.openAt - Date.now()) / 1000));

    const res = http.post(`${BASE}/api/v1/reservations`, JSON.stringify({ slotId, partySize: 2 }), auth(session));
    reserveTime.add(res.timings.duration);
    answerTime.add(Date.now() - data.openAt);
    if (res.status === 201) booked.add(1);
    else if (res.status === 409 && res.json('error.code') === 'SLOT_FULL') full.add(1);
    else { broken.add(1); console.error(`예상 밖 응답 ${res.status} ${String(res.body).slice(0, 200)}`); }
}

export function browse(data) {
    const start = Date.now();
    const res = http.get(`${BASE}/stores/${data.quietId}?date=${data.date}`);
    if (res.status !== 200) broken.add(1);
    (start < data.openAt ? calmTime : browseTime).add(res.timings.duration);
}

export function handleSummary(data) {
    const v = (name) => (data.metrics[name] ? data.metrics[name].values : {});
    const t = (name) => ['med', 'p(95)', 'p(99)'].map((k) => Math.round(v(name)[k])).join('/');
    const n = (name) => v(name).count || 0;
    const line = [__ENV.LABEL, VUS, n('booked'), n('full'), n('broken'), t('reserve_time'), t('answer_after_open'),
        t('browse_before'), t('browse_in_spike'), n('polls'), v('dropped_iterations').count || 0].join(' | ');
    return { stdout: `| ${line} |\n` };
}
