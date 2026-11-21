import { ApiError } from '@/lib/api/problem';
import { checkoutMessage, payPalCheckoutProblem, type CheckoutMessages } from './checkout-errors';

const err = (status: number, code: string, extra: Record<string, unknown> = {}) => new ApiError(status, code, code, {}, { status, code, ...extra });
const MESSAGES: CheckoutMessages = {
  prepaid: (date) => `prepaid ${date}`, blocked: 'blocked', rateLimited: 'rateLimited', notConfigured: 'notConfigured', paypalError: 'paypalError', generic: 'generic',
};

describe('checkout-errors', () => {
  it('classifies the PayPal checkout failures like the billing screen did', () => {
    expect(payPalCheckoutProblem(err(409, 'BILLING_STATE', { reason: 'PAGOPLUX_PREPAID', periodEnd: '2026-12-03T00:00:00Z' }))).toEqual({ kind: 'prepaid', periodEnd: '2026-12-03T00:00:00Z' });
    expect(payPalCheckoutProblem(err(409, 'BILLING_STATE', { reason: 'PAGOPLUX_PREPAID' }), '2026-12-09T00:00:00Z')).toEqual({ kind: 'prepaid', periodEnd: '2026-12-09T00:00:00Z' });
    expect(payPalCheckoutProblem(err(409, 'BILLING_STATE', { reason: 'PAGOPLUX_PREPAID' }))).toEqual({ kind: 'blocked' });
    expect(payPalCheckoutProblem(err(409, 'BILLING_STATE'))).toEqual({ kind: 'blocked' });
    expect(payPalCheckoutProblem(err(429, 'RATE_LIMITED'))).toEqual({ kind: 'rateLimited' });
    expect(payPalCheckoutProblem(err(503, 'PAYPAL_NOT_CONFIGURED'))).toEqual({ kind: 'notConfigured' });
    expect(payPalCheckoutProblem(err(503, 'SERVICE_BUSY'))).toEqual({ kind: 'generic' });
    expect(payPalCheckoutProblem(err(502, 'PAYPAL_ERROR'))).toEqual({ kind: 'paypalError' });
    expect(payPalCheckoutProblem(new Error('approveUrl'))).toEqual({ kind: 'generic' });
  });

  it('turns the problem into the screen text, formatting the prepaid end date', () => {
    const date = (iso: string) => iso.slice(0, 10);
    expect(checkoutMessage(err(409, 'BILLING_STATE', { reason: 'PAGOPLUX_PREPAID', periodEnd: '2026-12-03T00:00:00Z' }), MESSAGES, { date })).toBe('prepaid 2026-12-03');
    expect(checkoutMessage(err(429, 'RATE_LIMITED'), MESSAGES, { date })).toBe('rateLimited');
    expect(checkoutMessage(new TypeError('Failed to fetch'), MESSAGES, { date })).toBe('generic');
  });
});
