// 모든 화면이 쓰는 도우미와 로그인·회원가입·로그아웃

export class ApiError extends Error {
    constructor(code, message) {
        super(message);
        this.code = code;
    }
}

// CSRF 토큰은 서버가 쿠키로 주고, 헤더로 돌려보낸다 (SecurityConfig의 csrf.spa())
function cookie(name) {
    return document.cookie.split('; ').find(c => c.startsWith(name + '='))?.slice(name.length + 1) ?? '';
}

export async function api(method, path, body) {
    const file = body instanceof Blob; // 로고는 JSON으로 바꾸지 않고 그대로 보낸다
    let response;
    try {
        response = await fetch('/api/v1' + path, {
            method,
            headers: {'X-XSRF-TOKEN': cookie('XSRF-TOKEN'), ...(body && {'Content-Type': file ? body.type : 'application/json'})},
            body: file || !body ? body : JSON.stringify(body)
        });
    } catch {
        throw new ApiError('NETWORK', '서버에 연결하지 못했습니다. 인터넷 연결을 확인하고 다시 시도해 주세요.');
    }
    if (response.status === 204) return null;
    const data = await response.json().catch(() => null);
    if (response.ok) return data;
    const error = data?.error;
    if (error?.code === 'UNAUTHORIZED') goToLogin(); // 그 사이 로그인이 풀린 경우
    // details는 개발자용 정보라 입력 오류일 때만 보여준다
    const message = error?.code === 'INVALID_INPUT' && error.details ? `${error.message} (${error.details})` : error?.message;
    throw new ApiError(error?.code, message ?? '요청을 처리하지 못했습니다. 잠시 뒤에 다시 시도해 주세요.');
}

export function goToLogin() {
    location.href = '/login?next=' + encodeURIComponent(location.pathname + location.search);
}

export function showError(element, error) {
    if (!(error instanceof ApiError)) console.error(error);
    element.textContent = error instanceof ApiError ? error.message : '화면에 문제가 생겼습니다. 새로고침한 뒤 다시 시도해 주세요.';
    element.hidden = false;
}

// 작업하는 동안 버튼을 잠그고, 실패하면 풀고 이유를 보여준다. 성공 여부를 돌려준다.
// 성공해도 풀지 않는다: 다음 화면이 뜨기 전에 다시 눌러 가게가 두 개 생기는 일을 막는다. 같은 화면에 남는 작업은 직접 푼다
export async function run(button, errorElement, work) {
    errorElement.hidden = true;
    button.disabled = true;
    try {
        await work();
        return true;
    } catch (error) {
        showError(errorElement, error);
        button.disabled = false;
        return false;
    }
}

export function onSubmit(form, work) {
    form?.addEventListener('submit', event => {
        event.preventDefault();
        run(form.querySelector('[type=submit]'), form.querySelector('.form-error'), () => work(values(form)));
    });
}

export function values(form) {
    const result = {};
    for (const input of form.elements) {
        if (!input.name || (input.type === 'radio' && !input.checked)) continue;
        if (input.type === 'checkbox') { // 여러 개 고르는 칸은 목록으로 보낸다. 하나도 안 골라도 빈 목록
            result[input.name] ??= [];
            if (input.checked) result[input.name].push(input.value);
            continue;
        }
        result[input.name] = input.type === 'number' ? input.valueAsNumber : input.value;
    }
    return result;
}

export function confirmDialog(message, actionLabel) {
    const dialog = document.createElement('dialog');
    dialog.className = 'confirm';
    const text = document.createElement('p');
    text.textContent = message;
    const buttons = document.createElement('div');
    const no = button('닫기', 'btn btn-outline-primary');
    const yes = button(actionLabel, 'btn btn-primary');
    buttons.append(no, yes);
    dialog.append(text, buttons);
    document.body.append(dialog);
    dialog.showModal();
    return new Promise(resolve => {
        no.onclick = () => dialog.close();
        yes.onclick = () => dialog.close('yes');
        dialog.onclose = () => {
            dialog.remove();
            resolve(dialog.returnValue === 'yes');
        };
    });
}

function button(label, className) {
    const element = document.createElement('button');
    element.type = 'button';
    element.className = className;
    element.textContent = label;
    return element;
}

// 손님 컴퓨터의 시계가 틀려도 예약 오픈과 결제 마감을 서버 시각으로 센다
export function serverClock(element) {
    const offset = Number(element.dataset.serverNow) - Date.now();
    return () => Date.now() + offset;
}

export function duration(ms) {
    const total = Math.max(0, Math.ceil(ms / 1000));
    const days = Math.floor(total / 86400), hours = Math.floor(total % 86400 / 3600);
    const minutes = Math.floor(total % 3600 / 60), seconds = total % 60;
    if (days) return hours ? `${days}일 ${hours}시간` : `${days}일`;
    if (hours) return minutes ? `${hours}시간 ${minutes}분` : `${hours}시간`;
    if (minutes) return seconds ? `${minutes}분 ${seconds}초` : `${minutes}분`;
    return `${seconds}초`;
}

export async function goToPayment(reservationId) {
    const ready = await api('POST', `/reservations/${reservationId}/payment`);
    const mobile = /Android|iPhone|iPad/i.test(navigator.userAgent);
    location.href = mobile ? ready.redirectMobileUrl : ready.redirectPcUrl;
}

// 로그인 뒤 돌아갈 곳. 다른 사이트 주소를 넣은 링크로 손님을 보내지 못하게 우리 사이트 안만 허용한다
function nextPage() {
    const next = new URL(new URLSearchParams(location.search).get('next') ?? '/', location.origin);
    return next.origin === location.origin ? next : new URL('/', location.origin);
}

// crypto.randomUUID()는 HTTPS나 localhost에서만 된다
function randomHex() {
    return Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('');
}

async function login(email, password, prepare) {
    const member = await api('POST', '/sessions', {email, password});
    await prepare?.();
    const next = nextPage();
    const home = {OWNER: '/owner', ADMIN: '/admin/refunds'}[member.role];
    // 경로만 떼어 쓰면 '//다른사이트'가 될 수 있어 전체 주소로 이동한다
    location.href = next.pathname === '/' && home ? home : next.href;
}

onSubmit(document.getElementById('login-form'), form => login(form.email, form.password));
onSubmit(document.getElementById('signup-form'), async form => {
    await api('POST', '/members', form);
    await login(form.email, form.password);
});

// 비밀번호 찾기. 메일의 링크(#토큰)로 열면 새 비밀번호를 정하는 칸을 보여준다
const resetForm = document.getElementById('reset-form');
if (resetForm) {
    const requestForm = document.getElementById('reset-request-form');
    const token = location.hash.slice(1);
    resetForm.hidden = !token;
    requestForm.hidden = Boolean(token);
    onSubmit(requestForm, async form => {
        await api('POST', '/password-resets', form);
        requestForm.hidden = true;
        document.getElementById('reset-sent').hidden = false;
    });
    onSubmit(resetForm, async form => {
        await api('POST', '/password-resets/completion', {token, password: form.password});
        location.replace('/login?reset'); // 뒤로 가기로 다 쓴 링크에 돌아오지 않게 한다
    });
    addEventListener('hashchange', () => location.reload()); // 이 화면을 열어 둔 채 메일의 링크를 누른 경우
}

const withdrawForm = document.getElementById('withdraw-form');
onSubmit(withdrawForm, async form => {
    if (!await confirmDialog('탈퇴하면 되돌릴 수 없습니다. 탈퇴할까요?', '탈퇴하기')) {
        withdrawForm.querySelector('[type=submit]').disabled = false;
        return;
    }
    await api('POST', '/members/me/withdrawal', form);
    location.replace('/login?withdrawn');
});

// 체험 계정을 함께 쓰면 한 사람이 자리를 맡은 동안 다른 사람은 예약할 수 없다. 그래서 누를 때마다 새로 만든다
// 이 이메일 모양으로 체험 계정을 알아보고 하루 뒤에 지운다 (TrialCleaner). 바꾸면 그쪽도 함께 바꾼다
const trialButtons = document.querySelectorAll('[data-trial]');
trialButtons.forEach(button => button.addEventListener('click', async () => {
    trialButtons.forEach(other => other.disabled = true); // 둘을 이어서 누르면 계정이 두 개 생긴다
    const ok = await run(button, document.querySelector('.trial .form-error'), async () => {
        const role = button.dataset.trial;
        const email = `demo-${randomHex()}@example.com`; // example.com은 예시 전용 주소라 알림 메일이 남에게 가지 않는다
        const password = randomHex();
        await api('POST', '/members', {email, password, name: role === 'OWNER' ? '체험 사장님' : '체험 손님', phone: '010-0000-0000', role});
        // 예시 가게를 받지 못해도 체험은 할 수 있다 (직접 등록하면 된다)
        await login(email, password, () => role === 'OWNER' && api('POST', '/demo/store').catch(console.error));
    });
    if (!ok) trialButtons.forEach(other => other.disabled = false);
}));
// 뒤로 가기로 돌아오면 브라우저가 옛 화면(잠긴 버튼, 멈춘 번호표)을 그대로 보여주므로 새로 읽는다
addEventListener('pageshow', event => event.persisted && location.reload());
// 메뉴에서 지금 있는 곳 표시
for (const link of document.querySelectorAll('.site-links a')) {
    if ((location.pathname + '/').startsWith(link.pathname + '/')) link.setAttribute('aria-current', 'page');
}
document.querySelectorAll('[data-keep-next]').forEach(link => link.href += location.search);

// 새 알림을 바로 받는다 (SSE). 연결하면 서버가 먼저 지금 상태를 보내므로, 끊긴 사이에 온 알림도 놓치지 않는다
const bell = document.getElementById('bell');
let noticeStream;

function connectNotices() {
    // 보고 있는 탭만 연결한다. 브라우저는 한 사이트에 6개까지만 연결하므로 탭을 많이 열면 다른 요청이 막힌다
    if (document.hidden) {
        noticeStream?.close();
        noticeStream = null;
    } else if (!noticeStream) {
        noticeStream = new EventSource('/api/v1/notices/stream');
        noticeStream.addEventListener('unread', event => showUnread(JSON.parse(event.data)));
    }
}

function showUnread({count, latest}) {
    const badge = bell.querySelector('.bell-count');
    badge.hidden = count === 0;
    badge.textContent = count > 99 ? '99+' : count;
    bell.setAttribute('aria-label', count ? `알림, 읽지 않은 것 ${count}개` : '알림');

    const box = document.getElementById('new-notice');
    if (!latest) return box.replaceChildren();
    // 화면을 옮길 때마다 같은 알림이 다시 뜨지 않게 마지막으로 띄운 번호를 기억한다
    if (latest.id <= Number(localStorage.getItem('lastNotice'))) return;
    localStorage.setItem('lastNotice', latest.id);
    // 알림함에서는 목록에, 결제 결과 화면에서는 본문에 같은 내용이 이미 있다
    if (document.querySelector(`#notice-list[data-latest="${latest.id}"]`) || location.pathname.startsWith('/payments/')) return;
    const link = document.createElement('a');
    link.href = latest.type === 'VACANCY' ? latest.link : '/notices'; // 빈자리는 먼저 예약해야 잡을 수 있다
    link.textContent = latest.title;
    const close = button('닫기', 'link-button');
    close.onclick = () => box.replaceChildren();
    box.replaceChildren(link, close);
}

if (bell) {
    connectNotices();
    document.addEventListener('visibilitychange', connectNotices);
    const latest = document.querySelector('#notice-list:has(.unread)')?.dataset.latest;
    if (latest) api('PATCH', '/notices', {readUpTo: Number(latest)}).catch(console.error); // 실패하면 다음에 열 때 다시 읽음으로 바뀐다
}

document.querySelectorAll('[data-unwatch]').forEach(button => button.addEventListener('click', async () => {
    const ok = await run(button, document.querySelector('.watches .form-error'), () => api('DELETE', `/slots/${button.dataset.unwatch}/vacancy-watch`));
    if (ok) location.reload();
}));

document.getElementById('logout')?.addEventListener('click', async () => {
    try {
        await api('DELETE', '/sessions/current');
    } finally {
        location.href = '/';
    }
});
