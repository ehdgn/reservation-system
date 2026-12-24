// 앱 서버 2대를 실제로 띄워, 같은 일을 두 번 하거나 정원을 넘기지 않는지 확인한다 (약 6분).
// 프로젝트 폴더에서: node k6/two-servers.mjs        끝나면 컨테이너와 데이터를 지운다. 남기려면 뒤에 keep
//
// 두 서버의 @Scheduled 작업은 cron이라 같은 순간에 돈다. 그래서 환불, 메일, 빈자리 알림이 겹칠 조건이 저절로 만들어진다.
// 카카오페이는 이 파일 안의 가짜가 맡는다. 자기 장부가 있어 우리 DB가 아니라 실제로 나간 돈을 센다
import { execSync } from 'node:child_process';
import http from 'node:http';

const [A, B] = ['http://localhost:8081', 'http://localhost:8082'];
const COMPOSE = 'docker compose -p twoservers -f compose.yaml -f compose.two-servers.yaml';
const sh = (command) => execSync(command, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
const sql = (query) => sh(`${COMPOSE} exec -T -e MYSQL_PWD=reservation mysql mysql -N -ureservation reservation -e "${query}"`);
const sleep = (ms) => new Promise((done) => setTimeout(done, ms));
const RUN = Date.now();

let failed = 0;
function check(name, ok, detail) {
    if (!ok) failed++;
    console.log(`${ok ? '✅' : '❌'} ${name}: ${detail}`);
}
async function until(what, seconds, condition) {
    for (const end = Date.now() + seconds * 1000; Date.now() < end; await sleep(500)) if (await condition()) return true;
    console.log(`   (${seconds}초 안에 끝나지 않음: ${what})`);
    return false;
}

// ── 가짜 카카오페이 ──
const calls = []; // { server, action, tid }
const ledger = new Map(); // tid → { paid, canceled }
let hang = false; // 처리는 했는데 응답을 주지 않는다. 그사이 서버를 꺼서 "돈은 움직였는데 기록하지 못한" 상황을 만든다
let sequence = 0;
const kakao = http.createServer(async (req, res) => {
    let raw = '';
    for await (const chunk of req) raw += chunk;
    const body = JSON.parse(raw);
    const [, server, action] = req.url.match(/^\/(\w)\/.*\/(\w+)$/);
    const tid = body.tid ?? `T${++sequence}`;
    calls.push({ server, action, tid });
    const entry = ledger.get(tid) ?? { paid: 0, canceled: 0 };
    ledger.set(tid, entry);
    if (action === 'approve') entry.paid += body.total_amount;
    if (action === 'cancel') entry.canceled += body.cancel_amount;
    if (hang && (action === 'approve' || action === 'cancel')) return;
    await sleep(action === 'ready' ? 0 : 200); // 실제처럼 조금 걸려야 두 서버가 겹친다
    const at = '2026-01-01T12:00:00';
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify({
        ready: { tid, next_redirect_pc_url: 'http://localhost/pc', next_redirect_mobile_url: 'http://localhost/mobile' },
        approve: { approved_at: at },
        cancel: { status: 'CANCEL_PAYMENT' },
        order: { status: entry.paid ? 'SUCCESS_PAYMENT' : 'READY', approved_at: at, canceled_amount: { total: entry.canceled } },
    }[action]));
});
kakao.keepAliveTimeout = 100_000; // 기본 5초. 진짜 카카오페이는 쉬는 연결을 100초 넘게 두었다 (2026-12-24 확인). 앱은 30초까지 다시 쓴다
const count = (action, tid) => calls.filter((c) => c.action === action && c.tid === tid).length;
const split = (action, tids) => ['A', 'B'].map((s) => `${s} ${calls.filter((c) => c.server === s && c.action === action && tids.includes(c.tid)).length}건`).join(', ');

// ── 사용자 ──
async function call(base, method, path, session, body) {
    const res = await fetch(base + path, {
        method, redirect: 'manual', body: body && JSON.stringify(body),
        headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': 'x', Cookie: `XSRF-TOKEN=x${session ? `; SESSION=${session}` : ''}` },
    });
    const text = await res.text();
    return { status: res.status, body: text.startsWith('{') || text.startsWith('[') ? JSON.parse(text) : text, cookies: res.headers.getSetCookie() };
}
async function must(...args) {
    const res = await call(...args);
    if (res.status >= 300) throw new Error(`${args[1]} ${args[2]} → ${res.status} ${JSON.stringify(res.body).slice(0, 300)}`);
    return res.body;
}
async function user(name, role) {
    const email = `${name}-${RUN}@two.test`;
    await must(A, 'POST', '/api/v1/members', null, { email, password: 'password1234', name: '손님', phone: '010-1234-5678', role });
    const res = await call(A, 'POST', '/api/v1/sessions', null, { email, password: 'password1234' });
    return { email, session: res.cookies.find((c) => c.startsWith('SESSION=')).match(/=([^;]*)/)[1] };
}
async function store(owner, name, capacity, stayMinutes) {
    const { id } = await must(A, 'POST', '/api/v1/stores', owner.session, {
        name, address: '서울 마포구', phone: '02-000-0000', openTime: '11:00', closeTime: '23:00', slotIntervalMinutes: 60, stayMinutes,
        defaultCapacity: capacity, maxPartySize: 6, depositPerPerson: 5000, bookingOpenDaysBefore: 14, bookingOpenTime: '00:00',
    });
    await must(A, 'POST', `/api/v1/stores/${id}/slots`, owner.session, { from: DATE, to: DATE });
    const slots = await must(A, 'GET', `/api/v1/stores/${id}/slots?date=${DATE}`);
    return { id, at: (time) => slots.find((s) => s.startTime.startsWith(time)).id };
}
const DATE = new Date(Date.now() + (9 + 72) * 3600_000).toISOString().slice(0, 10); // 사흘 뒤. 전액 환불되는 날짜
const other = (i) => (i % 2 ? B : A);
const each = (list, work) => Promise.all(list.map(work));

// 줄을 서고 입장할 때까지 두 서버에 번갈아 묻는다. 입장한 시각(ms)을 돌려준다
async function enter(customer, storeId, i) {
    let ticket = await must(other(i), 'POST', `/api/v1/stores/${storeId}/queue-tickets`, customer.session);
    for (let turn = i + 1; ticket.status === 'WAITING'; turn++) {
        await sleep(300);
        ticket = await must(other(turn), 'GET', `/api/v1/queue-tickets/${ticket.id}`, customer.session);
    }
    return Date.parse(`${ticket.passExpiresAt}+09:00`) - 5 * 60_000;
}
const reserve = (base, customer, slotId, partySize = 2) => call(base, 'POST', '/api/v1/reservations', customer.session, { slotId, partySize });
const status = async (customer, id, base = A) => (await must(base, 'GET', `/api/v1/reservations/${id}`, customer.session)).status;

// 알림 연결(SSE)을 열어 두고 받은 시각을 모은다
async function listen(base, customer) {
    const events = [];
    const abort = new AbortController();
    const res = await fetch(`${base}/api/v1/notices/stream`, { headers: { Cookie: `SESSION=${customer.session}` }, signal: abort.signal });
    (async () => {
        for await (const chunk of res.body) {
            const data = Buffer.from(chunk).toString().match(/data: ?(\{.*\})/);
            if (data) events.push({ at: Date.now(), unread: JSON.parse(data[1]).count });
        }
    })().catch(() => {});
    return { events, close: () => abort.abort() };
}
async function mails(kind) {
    const { messages } = await (await fetch('http://localhost:8026/api/v1/messages?limit=2000')).json();
    const perPerson = new Map();
    for (const mail of messages.filter((m) => m.Subject.includes(kind))) {
        perPerson.set(mail.To[0].Address, (perPerson.get(mail.To[0].Address) ?? 0) + 1);
    }
    return perPerson;
}
const once = (map, people) => people.every((p) => map.get(p.email) === 1);
const total = (map) => [...map.values()].reduce((sum, n) => sum + n, 0);

async function run() {
    // 1. 빈 DB에 두 대가 동시에 켜진다: 표 만들기(Flyway)와 예시 식당 채우기가 겹친다
    const started = await until('두 서버 켜지기', 120, async () => (await each([A, B], (s) => fetch(`${s}/health`).then((r) => r.ok, () => false))).every(Boolean));
    if (!started) throw new Error('서버가 켜지지 않음');
    await until('예시 식당 채우기', 60, () => Number(sql('select count(*) from time_slots')) > 0);
    await sleep(8000);
    const [stores, names] = sql("select count(*), count(distinct s.name) from stores s join members m on m.id = s.owner_id where m.email = 'demo-owner@example.com'").split(/\s+/);
    check('동시에 처음 켜기', stores === '8' && names === '8', `예시 식당 ${stores}개, 서로 다른 이름 ${names}개 (8개여야 함)`);

    const owner = await user('owner', 'OWNER');
    const people = [];
    for (let i = 0; i < 600; i += 50) people.push(...await each([...Array(50).keys()], (n) => user(`c${i + n}`, 'CUSTOMER')));

    // 2. 로그인
    const visitor = await user('visitor', 'CUSTOMER');
    const seen = await call(B, 'GET', '/api/v1/notices', visitor.session);
    await must(B, 'DELETE', '/api/v1/sessions/current', visitor.session);
    const after = await call(A, 'GET', '/api/v1/notices', visitor.session);
    check('로그인', seen.status === 200 && after.status === 401, `A에서 로그인하고 B에서 조회 ${seen.status}, B에서 로그아웃한 뒤 A에서 조회 ${after.status}`);

    const victim = await user('victim', 'CUSTOMER');
    const guesses = await each([...Array(40).keys()], (i) => call(other(i), 'POST', '/api/v1/sessions', null, { email: victim.email, password: `guess-${i}` }));
    const checked = guesses.filter((r) => r.status === 401).length;
    check('비밀번호 대입', checked === 10 && guesses.filter((r) => r.status === 429).length === 30, `두 서버에 나눠 40번 시도, ${checked}번만 확인해 줌 (한도 10번)`);

    // 3. 대기열: 600명이 두 서버에 나눠 줄을 선다
    const hot = await store(owner, '두 서버 국밥', 20, 150);
    const entered = await each(people, (p, i) => enter(p, hot.id, i));
    const perSecond = new Map();
    entered.forEach((at) => perSecond.set(Math.floor(at / 1000), (perSecond.get(Math.floor(at / 1000)) ?? 0) + 1));
    const most = Math.max(...perSecond.values());
    check('대기열', most <= 100, `600명이 ${perSecond.size}초에 나눠 입장, 가장 많은 1초에 ${most}명 (한도 100명)`);

    // 4. 정원 20명. 이용 시간이 서로 겹치는 18, 19, 20시를 600명이 두 서버에서 동시에 노린다
    const times = ['18:00', '19:00', '20:00'].map(hot.at);
    const results = await each(people, (p, i) => reserve(other(i), p, times[Math.floor(i / 2) % 3]));
    const codes = {};
    results.forEach((r) => { const key = r.status === 201 ? '성공' : r.body?.error?.code ?? r.status; codes[key] = (codes[key] ?? 0) + 1; });
    check('초과 예약', codes['성공'] === 10 && codes.SLOT_FULL === 590, `2명씩 ${codes['성공']}팀 성공 (정원 20명), ${JSON.stringify(codes)}`);
    const holders = people.filter((_, i) => results[i].status === 201);
    const losers = people.filter((_, i) => results[i].status !== 201);

    // 5. 빈자리 알림: 두 서버가 5초마다 같은 순간에 자리를 찾는다
    const watchers = losers.slice(0, 100);
    await each(watchers, (p, i) => must(other(i), 'PUT', `/api/v1/slots/${times[1]}/vacancy-watch`, p.session, { partySize: 2 }));
    const held = results[people.indexOf(holders[0])].body.id;
    await must(B, 'PATCH', `/api/v1/reservations/${held}`, holders[0].session, { status: 'CANCELED' });
    const vacancyNotices = () => sql(`select count(*), count(distinct member_id) from notices where type = 'VACANCY' and time_slot_id = ${times[1]}`);
    await until('빈자리 알림', 30, () => vacancyNotices().startsWith('100'));
    await until('빈자리 메일', 90, async () => (await mails('자리가 났어요')).size >= 100);
    await sleep(12000); // 다음 차례에 한 번 더 보내지 않는지
    const [notices, noticed] = vacancyNotices().split(/\s+/);
    const vacancyMails = await mails('자리가 났어요');
    check('빈자리 알림', notices === '100' && noticed === '100', `신청 100명, 알림 ${notices}건 (서로 다른 손님 ${noticed}명)`);
    check('빈자리 메일', once(vacancyMails, watchers), `100명에게 ${total(vacancyMails)}통`);

    // 6. 같은 손님이 두 서버에서 동시에 다른 시간을 예약한다 (한 번에 하나만 맡을 수 있다)
    const calm = await store(owner, '두 서버 솥밥', 200, 60);
    const payers = losers.slice(100, 142);
    await each(payers, (p, i) => enter(p, calm.id, i));
    const pairs = await each(payers, (p) => Promise.all([reserve(A, p, calm.at('12:00')), reserve(B, p, calm.at('18:00'))]));
    const wins = pairs.map((pair) => pair.filter((r) => r.status === 201).length);
    const errors = pairs.flat().filter((r) => r.status >= 500).length;
    check('한 사람이 동시에 두 번', wins.every((n) => n === 1) && errors === 0, `${payers.length}명 모두 ${Math.min(...wins)}~${Math.max(...wins)}건 성공, 서버 오류 ${errors}건`);
    const booking = pairs.map((pair) => pair.find((r) => r.status === 201).body.id);

    // 7. 결제 승인 콜백이 두 서버에 동시에 온다. 알림 연결은 A와 B에 하나씩 열어 둔다
    const paying = payers.slice(0, 40);
    const streams = await each([A, B], (s) => listen(s, paying[0]));
    await sleep(500);
    const tids = [];
    const orders = await each(paying, async (p, i) => {
        const { orderId } = await must(other(i), 'POST', `/api/v1/reservations/${booking[i]}/payment`, p.session);
        return orderId;
    });
    for (const orderId of orders) tids.push(sql(`select tid from payments where order_id = '${orderId}'`));
    const approvedAt = Date.now();
    await each(orders, (id) => Promise.all([A, B].map((s) => call(s, 'GET', `/payments/kakao/${id}/approve?pg_token=t`))));
    const confirmed = (await each(paying, (p, i) => status(p, booking[i], other(i)))).filter((s) => s === 'CONFIRMED').length;
    check('결제 승인', confirmed === 40 && tids.every((t) => count('approve', t) === 1), `예약 확정 ${confirmed}/40, 카카오페이 승인 요청 ${tids.reduce((n, t) => n + count('approve', t), 0)}번 (${split('approve', tids)})`);
    await sleep(1500);
    const arrived = streams.map((s) => s.events.find((e) => e.at >= approvedAt && e.unread > 0));
    check('실시간 알림', arrived.every(Boolean), `A에 연결한 화면 ${arrived[0] ? arrived[0].at - approvedAt : '-'}ms, B에 연결한 화면 ${arrived[1] ? arrived[1].at - approvedAt : '-'}ms 만에 도착`);
    streams.forEach((s) => s.close());

    // 8. 가게가 같은 예약을 두 서버에서 동시에 취소한다. 환불과 메일은 두 서버의 10초 작업이 나눠 한다
    const cancels = await each(paying, (_, i) => Promise.all([A, B].map((s) => call(s, 'PATCH', `/api/v1/reservations/${booking[i]}`, owner.session, { status: 'CANCELED' }))));
    const oneEach = cancels.every((pair) => pair.filter((r) => r.status === 200).length === 1);
    await until('환불', 120, () => tids.every((t) => ledger.get(t).canceled > 0));
    await until('취소 메일', 60, async () => (await mails('취소')).size >= 40);
    await sleep(12000);
    const cancelCalls = tids.reduce((n, t) => n + count('cancel', t), 0);
    check('동시에 취소', oneEach, oneEach ? '40건 모두 한쪽만 성공' : JSON.stringify(cancels.map((p) => p.map((r) => r.status))));
    check('환불', tids.every((t) => ledger.get(t).canceled === ledger.get(t).paid), `받은 돈 ${tids.reduce((n, t) => n + ledger.get(t).paid, 0)}원, 돌려준 돈 ${tids.reduce((n, t) => n + ledger.get(t).canceled, 0)}원, 환불 요청 ${cancelCalls}번 (${split('cancel', tids)})`);
    const cancelMails = await mails('취소');
    check('취소 메일', once(cancelMails, paying), `40명에게 ${total(cancelMails)}통`);

    // 9. 돈은 움직였는데 기록하기 전에 서버가 죽는다. 남은 서버가 이어받아야 한다
    const [refunding, approving] = payers.slice(40);
    const [refundId, approveId] = booking.slice(40);
    const pay = async (p, id) => {
        const { orderId } = await must(A, 'POST', `/api/v1/reservations/${id}/payment`, p.session);
        return { orderId, tid: sql(`select tid from payments where order_id = '${orderId}'`) };
    };
    const first = await pay(refunding, refundId);
    await call(A, 'GET', `/payments/kakao/${first.orderId}/approve?pg_token=t`);
    const second = await pay(approving, approveId);
    hang = true;
    await must(B, 'PATCH', `/api/v1/reservations/${refundId}`, refunding.session, { status: 'CANCELED' });
    await until('환불 요청', 30, () => count('cancel', first.tid) > 0);
    const dead = calls.find((c) => c.action === 'cancel' && c.tid === first.tid).server;
    const [deadBase, alive] = dead === 'A' ? [A, B] : [B, A];
    call(deadBase, 'GET', `/payments/kakao/${second.orderId}/approve?pg_token=t`).catch(() => {}); // 응답을 듣기 전에 죽는다
    await until('승인 요청', 10, () => count('approve', second.tid) > 0);
    sh(`${COMPOSE} kill ${dead === 'A' ? 'app' : 'app2'}`);
    hang = false;
    const killedAt = Date.now();
    console.log(`   환불과 승인을 처리하던 ${dead} 서버를 강제로 껐음. 남은 서버가 이어받기를 기다리는 중 (2분 이상)`);
    const still = await call(alive, 'GET', '/api/v1/members/me/reservations', approving.session);
    check('한 대가 죽은 직후', still.status === 200, `남은 서버에서 다시 로그인하지 않고 조회 ${still.status}`);
    const state = (tid) => sql(`select status from payments where tid = '${tid}'`);
    await until('이어받기', 240, () => state(first.tid) === 'CANCELED' && state(second.tid) === 'APPROVED');
    const money = ledger.get(first.tid);
    check('환불 이어받기', state(first.tid) === 'CANCELED' && money.canceled === money.paid, `결제 상태 ${state(first.tid)}, 받은 돈 ${money.paid}원, 돌려준 돈 ${money.canceled}원, 환불 요청 ${count('cancel', first.tid)}번`);
    check('승인 이어받기', await status(approving, approveId, alive) === 'CONFIRMED' && count('approve', second.tid) === 1, `예약 ${await status(approving, approveId, alive)}, 승인 요청 ${count('approve', second.tid)}번, 꺼진 뒤 ${Math.round((Date.now() - killedAt) / 1000)}초`);

    const errorLines = sh(`${COMPOSE} logs --no-color app app2`).split('\n').filter((line) => line.includes(' ERROR '));
    check('서버 ERROR 로그', errorLines.length === 0, `${errorLines.length}줄`);
    errorLines.slice(0, 5).forEach((line) => console.log(`   ${line.slice(0, 260)}`));
}

try {
    sh(`${COMPOSE} down -v`);
    await new Promise((ready) => kakao.listen(9099, '127.0.0.1', ready));
    sh(`${COMPOSE} up -d --build`);
    await run();
} catch (e) {
    failed++;
    console.error('검증이 중간에 멈춤:', e.stderr ?? e);
} finally {
    if (process.argv[2] !== 'keep') sh(`${COMPOSE} down -v`);
    console.log(failed ? `\n문제 ${failed}개` : '\n모두 통과');
    process.exit(failed ? 1 : 0);
}
