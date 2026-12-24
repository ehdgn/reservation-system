// 운영자: 멈춘 환불 다시 시도하기, 직접 돌려줬음으로 표시하기
import {api, confirmDialog, onSubmit, run} from './app.js';

function reloadWith(message) {
    sessionStorage.setItem('notice', message);
    location.reload();
}
const message = sessionStorage.getItem('notice');
if (message) {
    sessionStorage.removeItem('notice');
    const element = document.getElementById('notice');
    element.textContent = message;
    element.hidden = false;
}

for (const item of document.querySelectorAll('[data-payment-id]')) {
    const path = `/admin/refunds/${item.dataset.paymentId}`;
    const retry = item.querySelector('[data-retry]');
    retry?.addEventListener('click', () => run(retry, item.querySelector('[data-retry-error]'), async () => {
        await api('POST', path + '/retry');
        reloadWith('다시 환불하고 있습니다. 10초쯤 뒤에 새로고침하세요. 목록에 남아 있으면 실패한 이유가 새로 적힙니다.');
    }));
    const form = item.querySelector('[data-manual]');
    onSubmit(form, async body => {
        if (!await confirmDialog(`${form.dataset.amount}을 손님에게 직접 돌려주셨나요? 표시하면 되돌릴 수 없고, 손님에게 환불 알림이 갑니다.`, '돌려줬습니다')) {
            form.querySelector('[type=submit]').disabled = false;
            return;
        }
        await api('POST', path + '/manual-completion', body);
        reloadWith('직접 돌려준 환불로 기록했습니다.');
    });
}
