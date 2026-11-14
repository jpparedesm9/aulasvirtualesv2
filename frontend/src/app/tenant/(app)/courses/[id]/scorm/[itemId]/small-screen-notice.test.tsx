import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { SmallScreenNotice, SMALL_SCREEN_QUERY } from './small-screen-notice';

const TEXT = 'Este contenido es de un tercero; si algo no se ve bien, prueba en pantalla completa o en una computadora';

function matchMedia(matches: (query: string) => boolean) {
  window.matchMedia = vi.fn((query: string) => ({
    matches: matches(query), media: query, onchange: null, addEventListener: vi.fn(), removeEventListener: vi.fn(), addListener: vi.fn(), removeListener: vi.fn(), dispatchEvent: vi.fn(),
  })) as unknown as typeof window.matchMedia;
}

afterEach(() => { delete (window as { matchMedia?: unknown }).matchMedia; });

describe('SmallScreenNotice', () => {
  it('appearsBelow768PixelsWithTheExactText', async () => {
    expect(SMALL_SCREEN_QUERY).toBe('(max-width: 767.98px)');
    matchMedia((q) => q === '(max-width: 767.98px)');
    const { container } = render(<SmallScreenNotice />);
    expect(screen.getByText(TEXT)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('isHiddenOnWideScreensAndWithoutMatchMedia', () => {
    matchMedia(() => false);
    const { unmount } = render(<SmallScreenNotice />);
    expect(screen.queryByText(TEXT)).toBeNull();
    unmount();
    delete (window as { matchMedia?: unknown }).matchMedia;
    render(<SmallScreenNotice />);
    expect(screen.queryByText(TEXT)).toBeNull();
  });
});
