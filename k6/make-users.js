// 손님을 미리 만들고 로그인해 둔다. 비밀번호 암호화(BCrypt)가 일부러 느려서, 측정할 때마다 하면 그 부하가 섞인다.
// 결과 파일에는 로그인 세션이 들어 있어 커밋하지 않는다 (k6/results/는 .gitignore)
import http from 'k6/http';

const BASE = 'http://app:8080';
const COUNT = Number(__ENV.USERS || 2000);
const RUN = Date.now();
const json = { 'Content-Type': 'application/json' };

export const options = { setupTimeout: '10m', vus: 1, iterations: 1 };

// 토큰 없이 POST 하면 403과 함께 새 CSRF 토큰 쿠키를 받는다
function csrfToken() {
    return http.post(`${BASE}/api/v1/sessions`, '{}', { headers: json }).cookies['XSRF-TOKEN'][0].value;
}

// 요청마다 빈 쿠키 저장소: 그러지 않으면 앞사람의 SESSION이 다음 로그인에 섞인다
function post(csrf, path, body) {
    return ['POST', `${BASE}${path}`, JSON.stringify(body),
        { headers: { ...json, 'X-XSRF-TOKEN': csrf }, cookies: { 'XSRF-TOKEN': csrf }, jar: new http.CookieJar() }];
}

export function setup() {
    const csrf = csrfToken();
    const people = [{ email: `owner-${RUN}@k6.test`, role: 'OWNER' }];
    for (let i = 0; i < COUNT; i++) people.push({ email: `c${i}-${RUN}@k6.test`, role: 'CUSTOMER' });

    const sessions = [];
    for (let from = 0; from < people.length; from += 50) {
        const group = people.slice(from, from + 50);
        http.batch(group.map((p) => post(csrf, '/api/v1/members', { ...p, password: 'password1234', name: '손님', phone: '010-1234-5678' })));
        http.batch(group.map((p) => post(csrf, '/api/v1/sessions', { email: p.email, password: 'password1234' }))).forEach((res) => {
            if (res.status !== 200) throw new Error(`로그인 실패: ${res.status} ${res.body}`);
            sessions.push(res.cookies.SESSION[0].value);
        });
    }
    return { csrf, owner: sessions[0], customers: sessions.slice(1) };
}

export default function () {}

export function handleSummary(data) {
    return { '/scripts/results/users.json': JSON.stringify(data.setup_data), stdout: `손님 ${data.setup_data.customers.length}명 준비\n` };
}
