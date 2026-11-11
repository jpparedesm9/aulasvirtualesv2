import { useState } from 'react';
import type { PeriodDto } from '@/lib/periods/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { PeriodSelect } from './period-select';

const period = (id: string, name: string, status: PeriodDto['status']): PeriodDto => ({ id, name, code: null, startsOn: null, endsOn: null, status, courseCount: null });
const periods = [period('p1', '2026-1', 'ACTIVE'), period('p2', '2025-2', 'CLOSED')];

function Harness({ allowClosed }: { allowClosed?: boolean }) {
  const [value, setValue] = useState('');
  return <><PeriodSelect id="ps" value={value} onChange={setValue} allowClosed={allowClosed} /><output>valor:{value || 'ninguno'}</output></>;
}
const serve = (list: PeriodDto[]) => vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(list));

describe('PeriodSelect', () => {
  afterEach(() => vi.restoreAllMocks());

  it('no se pinta si la institución no tiene periodos', async () => {
    serve([]);
    render(<Harness />);
    await new Promise((r) => setTimeout(r, 20));
    expect(screen.queryByRole('combobox')).toBeNull();
  });

  it('ofrece «Sin periodo» y un periodo por línea con su estado', async () => {
    serve(periods);
    const { container } = render(<Harness allowClosed />);
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    expect(screen.getAllByRole('option').map((o) => o.textContent)).toEqual(['Sin periodo', '2026-1 · Activo', '2025-2 · Cerrado']);
    await expectNoA11yViolations(container);
  });

  it('elige un periodo y vuelve a «Sin periodo»', async () => {
    serve(periods);
    render(<Harness />);
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(screen.getByRole('option', { name: '2026-1 · Activo' }));
    expect(screen.getByText('valor:p1')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(screen.getByRole('option', { name: 'Sin periodo' }));
    expect(screen.getByText('valor:ninguno')).toBeInTheDocument();
  });

  it('desactiva los periodos cerrados salvo que se admitan', async () => {
    serve(periods);
    const { unmount } = render(<Harness />);
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    expect(screen.getByRole('option', { name: '2025-2 · Cerrado' })).toHaveAttribute('aria-disabled', 'true');
    unmount();
    render(<Harness allowClosed />);
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    expect(screen.getByRole('option', { name: '2025-2 · Cerrado' })).not.toHaveAttribute('aria-disabled', 'true');
  });
});
