import type { ThemeSummary } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ThemesTable } from './themes-table';

const tokens = (bg: string, accent: string, fg: string, sans: string) => ({ color: { bg: { app: bg }, accent: { default: accent }, fg: { primary: fg } }, font: { sans } }) as unknown as ThemeSummary['tokens'];
const themes: ThemeSummary[] = [
  { code: 'aulas', name: 'Aulas', description: 'Por defecto', tokens: tokens('rgb(1, 2, 3)', 'rgb(4, 5, 6)', 'rgb(7, 8, 9)', 'Inter'), enabled: true },
  { code: 'campus', name: 'Campus', description: 'Académico', tokens: tokens('rgb(10, 11, 12)', 'rgb(13, 14, 15)', 'rgb(16, 17, 18)', 'Lora'), enabled: true },
];

describe('ThemesTable', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('paints the swatches from the theme data and marks the default theme', () => {
    const { container } = render(<ThemesTable initial={themes} />);
    const swatches = [...container.querySelectorAll<HTMLElement>('span[aria-hidden] > span[style]')].map((s) => s.style.background);
    expect(swatches).toEqual(['rgb(1, 2, 3)', 'rgb(4, 5, 6)', 'rgb(7, 8, 9)', 'rgb(10, 11, 12)', 'rgb(13, 14, 15)', 'rgb(16, 17, 18)']);
    expect(screen.getByText('Tema por defecto')).toBeInTheDocument();
    expect(screen.getByText('Inter')).toBeInTheDocument();
  });

  it('the default theme cannot be disabled', () => {
    render(<ThemesTable initial={themes} />);
    expect(screen.getByRole('switch', { name: 'Habilitar Aulas' })).toBeDisabled();
    expect(screen.getByRole('switch', { name: 'Habilitar Campus' })).toBeEnabled();
  });

  it('toggles a theme with PATCH and refetches', async () => {
    const calls: { url: string; method?: string; body?: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body });
      if (init?.method === 'PATCH') return Response.json({ ...themes[1], enabled: false });
      // La lista refleja el estado del servidor: Campus solo queda deshabilitado tras el PATCH.
      return Response.json([themes[0], { ...themes[1], enabled: !calls.some((c) => c.method === 'PATCH') }]);
    });
    render(<ThemesTable initial={themes} />);
    await userEvent.click(screen.getByRole('switch', { name: 'Habilitar Campus' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/platform/themes/campus' && c.method === 'PATCH' && c.body === '{"enabled":false}')).toBe(true));
    await waitFor(() => expect(screen.getByRole('switch', { name: 'Habilitar Campus' })).toHaveAttribute('aria-checked', 'false'));
  });
});
