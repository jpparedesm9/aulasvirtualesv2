import aulas from '@/lib/theme/fixtures/aulas.json';
import { setTokenAt } from '@/lib/theme/editor';
import { themeTokensSchema } from '@/lib/theme/schema';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { TokenFields } from './token-fields';

const base = themeTokensSchema.parse(aulas);

it('marks an invalid token, shows its error and resets to the base value', async () => {
  const onChange = vi.fn();
  render(<TokenFields base={base} current={setTokenAt(base, 'color.accent.default', '#112233')} onChange={onChange} errors={{ 'color.accent.default': 'color hex #RRGGBB' }} />);
  const input = screen.getByLabelText('Acento · default');
  expect(input).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByText('color hex #RRGGBB')).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Restablecer al valor del tema' }));
  expect(onChange).toHaveBeenCalledWith('color.accent.default', '#5d54e8');
});

it('emits only complete hex values and no reset button when unchanged', async () => {
  const onChange = vi.fn();
  render(<TokenFields base={base} current={base} onChange={onChange} errors={{}} />);
  expect(screen.queryByRole('button', { name: 'Restablecer al valor del tema' })).not.toBeInTheDocument();
  const input = screen.getByLabelText('Acento · hover');
  await userEvent.clear(input);
  await userEvent.type(input, '#ggg');
  expect(onChange).not.toHaveBeenCalledWith('color.accent.hover', '#ggg');
  expect(input).toHaveAttribute('aria-invalid', 'true');
});
