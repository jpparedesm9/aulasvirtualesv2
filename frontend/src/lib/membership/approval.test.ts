import { isPayPalApprovalUrl } from './approval';

describe('isPayPalApprovalUrl', () => {
  it.each([
    ['https://www.paypal.com/webapps/billing/subscriptions?ba_token=BA-1', true],
    ['https://www.sandbox.paypal.com/webapps/billing/subscriptions', true],
    ['https://paypal.com/x', true],
    ['http://www.paypal.com/x', false],
    ['https://evil.test/www.paypal.com', false],
    ['https://paypal.com.evil.test/x', false],
    ['https://notpaypal.com/x', false],
    ['https://user:pw@www.paypal.com/x', false],
    ['javascript:alert(1)', false],
    ['/relative', false],
  ])('%s -> %s', (url, ok) => {
    expect(isPayPalApprovalUrl(url)).toBe(ok);
  });
});
