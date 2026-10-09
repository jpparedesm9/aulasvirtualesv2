import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { SaveStatus } from './save-status';
import type { AutosaveStatus } from './use-autosave';

const ui = (status: AutosaveStatus, extra: { detail?: string | null; onRetry?: () => void; onResolve?: () => void } = {}) =>
  <SaveStatus status={status} onRetry={extra.onRetry ?? (() => {})} onResolve={extra.onResolve ?? (() => {})} detail={extra.detail} />;
const live = () => screen.getByRole('status');

describe('SaveStatus', () => {
  it.each([
    ['saved', 'Guardado'], ['saving', 'Guardando…'], ['pending', 'Cambios sin guardar'], ['invalid', 'Cambios sin guardar: corrige los campos marcados'],
    ['error', 'Error al guardar'], ['offline', 'Sin conexión'], ['conflict', 'Conflicto: otra sesión guardó cambios'],
  ] as const)('shows the %s text', (status, text) => {
    const { container } = render(ui(status));
    expect(container.querySelector('[data-save-status]')).toHaveTextContent(text);
  });

  it('announces a problem and its recovery, not the pending/saving/saved cycle', () => {
    const { rerender } = render(ui('saved'));
    for (const s of ['pending', 'saving', 'saved'] as const) {
      rerender(ui(s));
      expect(live()).toBeEmptyDOMElement();
    }
    rerender(ui('error', { detail: 'Fallo' }));
    expect(live()).toHaveTextContent('Error al guardar: Fallo');
    rerender(ui('pending'));
    rerender(ui('saving'));
    expect(live()).toHaveTextContent('Error al guardar: Fallo');
    rerender(ui('saved'));
    expect(live()).toHaveTextContent('Guardado');
  });

  it('offers Reintentar on errors and Resolver on conflicts', async () => {
    const onRetry = vi.fn();
    const onResolve = vi.fn();
    const { rerender } = render(ui('error', { onRetry }));
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(onRetry).toHaveBeenCalledTimes(1);
    rerender(ui('conflict', { onResolve }));
    await userEvent.click(screen.getByRole('button', { name: 'Resolver' }));
    expect(onResolve).toHaveBeenCalledTimes(1);
    rerender(ui('saved'));
    expect(screen.queryByRole('button')).toBeNull();
  });

  it.each(['saved', 'saving', 'pending', 'invalid', 'error', 'offline', 'conflict'] as const)('has no axe violations in %s', async (status) => {
    const { container } = render(ui(status));
    await expectNoA11yViolations(container);
  });
});
