import aulas from '@/lib/theme/fixtures/aulas.json';
import { setTokenAt } from '@/lib/theme/editor';
import { themeTokensSchema } from '@/lib/theme/schema';
import { checkContrast, violationKey } from '@/lib/theme/contrast';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { TokenFields } from './token-fields';

const base = themeTokensSchema.parse(aulas);

it('marks an invalid token, shows its error and resets to the base value', async () => {
  const onChange = vi.fn();
  render(<TokenFields base={base} current={setTokenAt(base, 'color.accent.default', '#112233')} onChange={onChange} errors={{ 'color.accent.default': 'color hex #RRGGBB' }} contrast={[]} savedKeys={new Set()} />);
  const input = screen.getByLabelText('Acento · default');
  expect(input).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByText('color hex #RRGGBB')).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Restablecer al valor del tema' }));
  expect(onChange).toHaveBeenCalledWith('color.accent.default', '#5d54e8');
});

it('emits only complete hex values and no reset button when unchanged', async () => {
  const onChange = vi.fn();
  render(<TokenFields base={base} current={base} onChange={onChange} errors={{}} contrast={[]} savedKeys={new Set()} />);
  expect(screen.queryByRole('button', { name: 'Restablecer al valor del tema' })).not.toBeInTheDocument();
  const input = screen.getByLabelText('Acento · hover');
  await userEvent.clear(input);
  await userEvent.type(input, '#ggg');
  expect(onChange).not.toHaveBeenCalledWith('color.accent.hover', '#ggg');
  expect(input).toHaveAttribute('aria-invalid', 'true');
});

const mutedGris = setTokenAt(base, 'color.fg.muted', '#bbbbbb');

it('muestra la proporción bajo el campo que incumple y lo marca como inválido', () => {
  const noop = vi.fn();
  render(<TokenFields base={base} current={mutedGris} onChange={noop} errors={{}} contrast={checkContrast(mutedGris)} savedKeys={new Set()} />);
  expect(screen.getByLabelText('Textos · muted')).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByText('Contraste 1,79 a 1 con Fondos · sidebar; mínimo 4,5 a 1')).toBeInTheDocument();
});

it('lo que ya incumplía al cargar es un aviso, no un error', () => {
  const v = checkContrast(mutedGris);
  render(<TokenFields base={base} current={mutedGris} onChange={vi.fn()} errors={{}} contrast={v} savedKeys={new Set(v.map(violationKey))} />);
  expect(screen.getByLabelText('Textos · muted')).not.toHaveAttribute('aria-invalid');
  const aviso = screen.getByText(/mínimo 4,5 a 1/);
  expect(aviso).toHaveClass('text-status-warning-fg');
  expect(aviso).toHaveTextContent(/^Aviso: Contraste/);
});

it('abre el grupo del campo con error de contraste', () => {
  render(<TokenFields base={base} current={mutedGris} onChange={vi.fn()} errors={{}} contrast={checkContrast(mutedGris)} savedKeys={new Set()} />);
  expect(screen.getByText('Textos').closest('details')).toHaveAttribute('open');
});

it('sin violaciones no hay texto de contraste y axe pasa', async () => {
  const { container } = render(<TokenFields base={base} current={base} onChange={vi.fn()} errors={{}} contrast={[]} savedKeys={new Set()} />);
  expect(screen.queryByText(/Contraste/)).not.toBeInTheDocument();
  await expectNoA11yViolations(container);
});

it('el grupo abierto por un error no se cierra al corregirlo', () => {
  const props = { base, onChange: vi.fn(), errors: {}, savedKeys: new Set<string>() };
  const { rerender } = render(<TokenFields {...props} current={mutedGris} contrast={checkContrast(mutedGris)} />);
  const group = screen.getByText('Textos').closest('details')!;
  expect(group).toHaveAttribute('open');
  rerender(<TokenFields {...props} current={base} contrast={[]} />);
  expect(screen.getByText('Textos').closest('details')).toHaveAttribute('open');
});
