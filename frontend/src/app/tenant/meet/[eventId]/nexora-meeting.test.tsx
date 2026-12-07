import { act, renderWithProviders as render, screen } from '@/test/render';
import NexoraMeetingRoom from './nexora-meeting';

const SERVER = 'https://nexora.example';
const SRC = `${SERVER}/ui/v1/nexora-meeting.js`;
const scripts = (src = SRC) => Array.from(document.scripts).filter((s) => s.src === src);
const element = () => document.querySelector('nexora-meeting');

// jsdom does not load external scripts nor register the element: `customElements.whenDefined` is replaced by a promise the test settles
// (the script is only observed through its `error` event, which the test dispatches by hand).
let definitions: Array<() => void> = [];
const define = async () => { await act(async () => { definitions.forEach((resolve) => resolve()); }); };

beforeEach(() => {
  definitions = [];
  vi.spyOn(customElements, 'whenDefined').mockImplementation(() => new Promise((resolve) => { definitions.push(() => resolve(HTMLElement as unknown as CustomElementConstructor)); }));
});
afterEach(() => {
  vi.restoreAllMocks();
  document.querySelectorAll('script[src*="nexora"]').forEach((s) => s.remove());
});

function room(props: Partial<Parameters<typeof NexoraMeetingRoom>[0]> = {}) {
  const onLeft = vi.fn();
  const onError = vi.fn();
  const view = render(<NexoraMeetingRoom serverUrl={SERVER} token="tok-nexora" locale="es" onLeft={onLeft} onError={onError} {...props} />);
  return { ...view, onLeft, onError };
}

describe('NexoraMeetingRoom', () => {
  it('loadsScriptOnceFromServerUrl', () => {
    const first = room();
    expect(scripts()).toHaveLength(1);
    expect(scripts()[0]).toHaveAttribute('type', 'module');
    // a second room (or the strict mode remount) reuses the script already in the page
    room();
    first.rerender(<NexoraMeetingRoom serverUrl={SERVER} token="tok-nexora" locale="es" onLeft={vi.fn()} onError={vi.fn()} />);
    expect(scripts()).toHaveLength(1);
    // a server URL with a trailing slash points at the same file
    room({ serverUrl: `${SERVER}/` });
    expect(scripts()).toHaveLength(1);
  });

  it('shows the loading state until the element is defined', async () => {
    room();
    expect(screen.getByRole('status', { name: 'Entrando a la reunión…' })).toBeInTheDocument();
    expect(element()).toBeNull();
    await define();
    expect(screen.queryByRole('status')).toBeNull();
    expect(element()).not.toBeNull();
  });

  it('rendersElementWithTokenAndLocale', async () => {
    room({ locale: 'en' });
    await define();
    const el = element()!;
    expect(el).toHaveAttribute('token', 'tok-nexora');
    expect(el).toHaveAttribute('locale', 'en');
    // the page, not the element, sets the height: the container fills the room area
    expect(el.parentElement).toHaveClass('h-full');
  });

  it('does not touch the script when the element is already registered', async () => {
    vi.spyOn(customElements, 'get').mockReturnValue(HTMLElement as unknown as CustomElementConstructor);
    room();
    expect(scripts()).toHaveLength(0);
    await define();
    expect(element()).not.toBeNull();
  });

  it.each(['left', 'ended', 'kicked', 'suspended', 'replaced', 'error'])('reportsLeftReason: forwards the reason %s', async (reason) => {
    const { onLeft } = room();
    await define();
    element()!.dispatchEvent(new CustomEvent('left', { detail: { reason } }));
    expect(onLeft).toHaveBeenCalledExactlyOnceWith(reason);
  });

  it('reportsLeftReason: an unknown or missing reason is an error', async () => {
    const { onLeft } = room();
    await define();
    element()!.dispatchEvent(new CustomEvent('left', { detail: { reason: 'whatever' } }));
    element()!.dispatchEvent(new CustomEvent('left'));
    expect(onLeft.mock.calls).toEqual([['error'], ['error']]);
  });

  it('reportsErrorWhenScriptFails', () => {
    const { onError } = room();
    scripts()[0]!.dispatchEvent(new Event('error'));
    expect(onError).toHaveBeenCalledTimes(1);
    // the failed script is removed so a retry inserts a fresh one
    expect(scripts()).toHaveLength(0);
    room();
    expect(scripts()).toHaveLength(1);
  });

  it.each([
    ['plain http outside localhost', 'http://nexora.example'],
    ['a javascript: URL', 'javascript:alert(1)'],
    ['text that is not a URL', 'nexora'],
    ['an empty value', ''],
    ['credentials in the URL', 'https://user:pass@nexora.example'],
    ['a query string', 'https://nexora.example/?x=1'],
  ])('reportsErrorWhenScriptFails: refuses %s without inserting a script', (_name, serverUrl) => {
    const { onError } = room({ serverUrl });
    expect(onError).toHaveBeenCalledTimes(1);
    expect(document.querySelector('script[src*="nexora"]')).toBeNull();
    expect(element()).toBeNull();
  });

  it('accepts http only for localhost', () => {
    const { onError } = room({ serverUrl: 'http://localhost:8788' });
    expect(onError).not.toHaveBeenCalled();
    expect(scripts('http://localhost:8788/ui/v1/nexora-meeting.js')).toHaveLength(1);
  });

  it('removesElementOnUnmount', async () => {
    const { unmount, onLeft } = room();
    await define();
    const el = element()!;
    unmount();
    expect(element()).toBeNull();
    el.dispatchEvent(new CustomEvent('left', { detail: { reason: 'left' } }));
    expect(onLeft).not.toHaveBeenCalled();
  });

  it('does not render the element when it is defined after the room is gone', async () => {
    const { unmount } = room();
    unmount();
    await define();
    expect(element()).toBeNull();
  });
});
