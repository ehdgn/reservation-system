// 예약하기: 줄 서기 → 차례 기다리기 → 예약(10분 맡아두기) → 카카오페이로 이동
import {api, duration, goToLogin, goToPayment, serverClock, showError} from './app.js';

const form = document.getElementById('booking');
if (form) setUp();

function setUp() {
    const {storeId, date} = form.dataset;
    const deposit = Number(form.dataset.deposit);
    const opensAt = Number(form.dataset.opensAt);
    const lineOpensAt = Number(form.dataset.lineOpensAt);
    const now = serverClock(form);
    const party = document.getElementById('party-size');
    const submit = form.querySelector('[type=submit]');
    const error = form.querySelector('.form-error');
    const opening = document.getElementById('opening');
    const slots = [...form.querySelectorAll('.slot')];

    const dialog = document.getElementById('queue');
    const label = document.getElementById('queue-label');
    const number = document.getElementById('queue-number');
    const hint = document.getElementById('queue-hint');
    const stop = document.getElementById('queue-stop');
    let stopped = false;

    // 고른 인원보다 자리가 적은 시간은 고를 수 없게 한다 (최종 확인은 서버가 한다)
    function refreshSlots() {
        for (const slot of slots) {
            const input = slot.querySelector('input');
            input.disabled = slot.dataset.started === 'true' || Number(slot.dataset.remaining) < Number(party.value);
            if (input.disabled) input.checked = false;
        }
    }

    function refreshButton() {
        const current = now();
        const early = current < opensAt;
        opening.hidden = !early;
        if (early) opening.textContent = `${duration(opensAt - current)} 뒤에 예약이 열립니다.`
            + (current < lineOpensAt ? ` ${Math.round((opensAt - lineOpensAt) / 60000)}분 전부터 줄을 설 수 있습니다.` : ' 지금 줄을 서면 열리는 순서대로 입장합니다.');
        if (!submit || submit.hasAttribute('data-login-first')) return;
        submit.disabled = current < lineOpensAt;
        const amount = (deposit * Number(party.value)).toLocaleString('ko-KR');
        submit.textContent = early ? '미리 줄 서기' : `예약금 ${amount}원 결제하고 예약하기`;
    }

    async function loadRemaining() {
        for (const fresh of await api('GET', `/stores/${storeId}/slots?date=${date}`)) {
            const slot = slots.find(s => s.querySelector('input').value === String(fresh.id));
            if (!slot || slot.dataset.started === 'true') continue;
            slot.dataset.remaining = fresh.remaining;
            slot.querySelector('.slot-left').textContent = fresh.remaining === 0 ? '마감' : `${fresh.remaining}자리`;
        }
        refreshSlots();
    }

    // 차례가 되면 true, 손님이 그만두면 false.
    // 오픈 전에 받아 둔 입장권이 있으면 바로 입장으로 나오는데, 아직 예약은 안 되므로 열릴 때까지 계속 줄을 확인한다
    async function waitForTurn() {
        let ticket = await api('POST', `/stores/${storeId}/queue-tickets`);
        while (ticket.status === 'WAITING' || now() < opensAt) {
            const early = now() < opensAt;
            label.textContent = '내 앞에 기다리는 사람';
            number.textContent = ticket.ahead.toLocaleString('ko-KR');
            number.hidden = false;
            hint.textContent = early
                ? `${duration(opensAt - now())} 뒤에 입장을 시작합니다. 창을 닫지 마세요.`
                : '차례가 되면 자동으로 예약합니다. 창을 닫지 마세요.';
            // 뒤쪽일수록 덜 자주 물어봐 서버 부담을 줄인다
            await new Promise(resolve => setTimeout(resolve, ticket.ahead > 200 ? 5000 : 2000));
            if (stopped) return false;
            try {
                ticket = ticket.status === 'WAITING'
                    ? await api('GET', `/queue-tickets/${ticket.id}`)
                    : await api('POST', `/stores/${storeId}/queue-tickets`);
            } catch (e) {
                if (e.code === 'NETWORK') continue; // 잠깐 끊긴 것. 순서는 서버에 남아 있다
                if (e.code === 'RESOURCE_NOT_FOUND') e.message = '입장할 차례가 지나갔습니다. 다시 예약하기를 눌러 줄을 서 주세요.';
                throw e;
            }
        }
        return !stopped;
    }

    async function book(slotId, partySize) {
        if (!await waitForTurn()) return;
        label.textContent = '자리를 맡고 있습니다';
        number.hidden = true;
        hint.textContent = '';
        stop.hidden = true; // 여기서부터는 되돌리려면 예약 취소를 해야 한다
        const reservation = await api('POST', '/reservations', {slotId, partySize});
        label.textContent = '카카오페이로 이동합니다';
        hint.textContent = '10분 안에 결제하면 예약이 확정됩니다.';
        try {
            await goToPayment(reservation.id);
        } catch (e) {
            console.error(e);
            location.href = '/reservations#payment-failed'; // 자리는 맡아 뒀으니 내 예약에서 다시 결제할 수 있다
        }
    }

    form.addEventListener('submit', async event => {
        event.preventDefault();
        if (submit.hasAttribute('data-login-first')) return goToLogin();
        const chosen = form.querySelector('input[name=slotId]:checked');
        error.hidden = true;
        stopped = false;
        stop.hidden = false;
        number.hidden = true;
        label.textContent = '줄을 서고 있습니다';
        hint.textContent = '';
        const day = new Date(date).toLocaleDateString('ko-KR', {month: 'long', day: 'numeric', weekday: 'short', timeZone: 'UTC'});
        const time = chosen.closest('.slot').querySelector('strong').textContent;
        document.getElementById('queue-choice').textContent = `${day} ${time}, ${party.value}명`;
        dialog.showModal();
        try {
            await book(Number(chosen.value), Number(party.value));
            if (stopped) dialog.close();
        } catch (e) {
            dialog.close();
            showError(error, e);
            error.scrollIntoView({block: 'center'});
            if (e.code === 'SLOT_FULL') await loadRemaining().catch(console.error);
        }
    });
    stop.addEventListener('click', () => {
        stopped = true;
        dialog.close();
    });
    dialog.addEventListener('cancel', event => { // Esc 키
        if (stop.hidden) event.preventDefault();
        else stopped = true;
    });
    party.addEventListener('change', () => {
        refreshSlots();
        refreshButton();
    });
    // 카카오페이에서 뒤로 가기로 돌아오면 멈춘 번호표가 그대로 보이므로 새로 읽는다
    addEventListener('pageshow', event => event.persisted && location.reload());

    refreshSlots();
    refreshButton();
    setInterval(refreshButton, 1000);
    document.querySelector('.days [aria-current]')?.scrollIntoView({block: 'nearest', inline: 'center'});
}
