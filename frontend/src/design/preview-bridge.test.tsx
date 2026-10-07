import { act, render } from '@testing-library/react';
import aulas from '@/lib/theme/fixtures/aulas.json';
import { PreviewBridge } from './preview-bridge';

const post = (data: unknown, origin = window.location.origin) =>
  act(() => { window.dispatchEvent(new MessageEvent('message', { data, origin, source: window.parent })); });

afterEach(() => { document.getElementById('preview')?.remove(); });

describe('PreviewBridge', () => {
  it('inserts <style id="preview"> carrying the CSP nonce and applies theme attributes', () => {
    render(<PreviewBridge nonce="abc123" />);
    post({ type: 'theme-preview', tokens: { ...aulas, colorScheme: 'dark' } });
    const style = document.getElementById('preview') as HTMLStyleElement;
    expect(style.nonce).toBe('abc123');
    expect(style.textContent).toMatch(/^:root\{/);
    expect(document.documentElement.getAttribute('data-theme')).toBe('dark');
    document.documentElement.setAttribute('data-theme', 'light');
  });
  it('ignores foreign origins, other message types and invalid tokens', () => {
    render(<PreviewBridge nonce="abc123" />);
    post({ type: 'theme-preview', tokens: aulas }, 'https://evil.example');
    post({ type: 'other', tokens: aulas });
    post({ type: 'theme-preview', tokens: { nope: true } });
    expect(document.getElementById('preview')).toBeNull();
  });
  it('ignores messages whose source is not window.parent', () => {
    render(<PreviewBridge nonce="abc123" />);
    act(() => { window.dispatchEvent(new MessageEvent('message', { data: { type: 'theme-preview', tokens: aulas }, origin: window.location.origin, source: null })); });
    expect(document.getElementById('preview')).toBeNull();
  });
});
