import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { cell, columns } from './fixtures';
import { CellEditor } from './cell-editor';

const exam = columns[1]!;
const attitude = columns[2]!;

describe('CellEditor', () => {
  it('Intro valida y envía; Tab envía y avanza', async () => {
    const onSubmit = vi.fn().mockResolvedValue(null);
    render(<CellEditor column={exam} cell={cell({ points: 8 })} label="Examen — Ana" onSubmit={onSubmit} onCancel={vi.fn()} />);
    const input = screen.getByRole('textbox', { name: 'Examen — Ana' });
    expect(input).toHaveFocus();
    await userEvent.clear(input);
    await userEvent.type(input, '8.5{Enter}');
    expect(onSubmit).toHaveBeenLastCalledWith({ points: 8.5 }, 'down');
    await userEvent.clear(input);
    await userEvent.type(input, '9');
    await userEvent.tab();
    expect(onSubmit).toHaveBeenLastCalledWith({ points: 9 }, 'next');
  });

  it('sin cambios no envía nada y vacío borra la nota', async () => {
    const onSubmit = vi.fn().mockResolvedValue(null);
    render(<CellEditor column={exam} cell={cell({ points: 8 })} label="Examen — Ana" onSubmit={onSubmit} onCancel={vi.fn()} />);
    const input = screen.getByRole('textbox');
    await userEvent.type(input, '{Enter}');
    expect(onSubmit).toHaveBeenLastCalledWith(undefined, 'down');
    await userEvent.clear(input);
    await userEvent.type(input, '{Enter}');
    expect(onSubmit).toHaveBeenLastCalledWith({ points: null }, 'down');
  });

  it('muestra el error del servidor que devuelve onSubmit', async () => {
    const onSubmit = vi.fn().mockResolvedValue({ reason: 'negative' });
    render(<CellEditor column={exam} cell={undefined} label="Examen — Ana" onSubmit={onSubmit} onCancel={vi.fn()} />);
    await userEvent.type(screen.getByRole('textbox'), '5{Enter}');
    expect(await screen.findByText('La nota no puede ser negativa.')).toBeInTheDocument();
  });

  it('las cualitativas eligen una etiqueta; Esc cancela', async () => {
    const onSubmit = vi.fn().mockResolvedValue(null);
    const onCancel = vi.fn();
    render(<CellEditor column={attitude} cell={cell({ label: 'B' })} label="Actitud — Ana" onSubmit={onSubmit} onCancel={onCancel} />);
    const select = screen.getByRole('combobox', { name: 'Actitud — Ana' });
    expect(select).toHaveValue('B');
    await userEvent.selectOptions(select, 'A');
    await userEvent.keyboard('{Enter}');
    expect(onSubmit).toHaveBeenLastCalledWith({ label: 'A' }, 'down');
    await userEvent.keyboard('{Escape}');
    expect(onCancel).toHaveBeenCalled();
  });

  it('no tiene violaciones de axe con un error', async () => {
    const { container } = render(<CellEditor column={exam} cell={undefined} label="Examen — Ana" onSubmit={vi.fn()} onCancel={vi.fn()} />);
    await userEvent.type(screen.getByRole('textbox'), 'x{Enter}');
    expect(screen.getByText('Escribe un número.')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});
