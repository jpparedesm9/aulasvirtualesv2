import aulas from '@/lib/theme/fixtures/aulas.json';
import type { ThemeSummary } from '@/lib/api/types';
import { setTokenAt } from '@/lib/theme/editor';
import { themeTokensSchema } from '@/lib/theme/schema';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { CatalogPicker } from './catalog-picker';

const base = themeTokensSchema.parse(aulas);
const dark = setTokenAt(base, 'colorScheme', 'dark');
const catalog: ThemeSummary[] = [
  { code: 'aulas', name: 'Aulas', description: 'Tema base', tokens: base, enabled: true },
  { code: 'slate', name: 'Slate', description: 'Tema oscuro', tokens: dark, enabled: true },
  { code: 'old', name: 'Antiguo', description: 'Deshabilitado', tokens: base, enabled: false },
];

describe('CatalogPicker', () => {
  it('lists enabled themes, marks the current one and picks directly when there are no pending changes', async () => {
    const onPick = vi.fn();
    render(<CatalogPicker catalog={catalog} themeCode="aulas" base={base} tokens={base} onPick={onPick} />);
    expect(screen.getByText('Actual')).toBeInTheDocument();
    expect(screen.queryByText('Antiguo')).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Usar este tema' }));
    expect(onPick).toHaveBeenCalledWith('slate');
  });

  it('asks for confirmation when there are pending overrides, and the dialog is closed by the caller after confirming', async () => {
    const onPick = vi.fn();
    render(<CatalogPicker catalog={catalog} themeCode="aulas" base={base} tokens={setTokenAt(base, 'color.accent.default', '#112233')} onPick={onPick} />);
    await userEvent.click(screen.getByRole('button', { name: 'Usar este tema' }));
    expect(onPick).not.toHaveBeenCalled();
    expect(await screen.findByRole('alertdialog', { name: '¿Cambiar de tema?' })).toBeInTheDocument();
    await userEvent.click(screen.getAllByRole('button', { name: 'Usar este tema' }).at(-1)!);
    expect(onPick).toHaveBeenCalledWith('slate');
    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
  });

  it('keeps the current theme even if disabled', () => {
    render(<CatalogPicker catalog={catalog} themeCode="old" base={base} tokens={base} onPick={vi.fn()} />);
    expect(screen.getByText('Antiguo')).toBeInTheDocument();
  });
});
