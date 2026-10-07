import { useState } from 'react';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Checkbox, ColorField, Field, Input, PasswordInput, RadioGroup, Select, Switch, Textarea } from '@/components/ui';

describe('Field + Input', () => {
  it('wires label, help and error via aria-describedby and aria-invalid', async () => {
    const { container } = render(
      <Field htmlFor="email" label="Correo" help="Usa el institucional" error="Introduce un correo válido" required>
        <Input id="email" defaultValue="x" />
      </Field>,
    );
    const input = screen.getByLabelText(/Correo/);
    expect(input).toHaveAttribute('aria-invalid', 'true');
    const described = input.getAttribute('aria-describedby')!.split(' ');
    expect(described.map((id) => document.getElementById(id)?.textContent)).toEqual(expect.arrayContaining(['Usa el institucional', 'Introduce un correo válido']));
    expect(screen.getByText('Introduce un correo válido')).toHaveAttribute('role', 'alert');
    await expectNoA11yViolations(container);
  });
});

describe('PasswordInput', () => {
  it('toggles visibility with an aria-pressed button', async () => {
    render(<Field htmlFor="pw" label="Contraseña"><PasswordInput id="pw" showLabel="Mostrar" hideLabel="Ocultar" /></Field>);
    const input = screen.getByLabelText('Contraseña');
    expect(input).toHaveAttribute('type', 'password');
    await userEvent.click(screen.getByRole('button', { name: 'Mostrar' }));
    expect(input).toHaveAttribute('type', 'text');
    expect(screen.getByRole('button', { name: 'Ocultar' })).toHaveAttribute('aria-pressed', 'true');
  });
});

describe('Select', () => {
  function Demo() {
    const [v, setV] = useState('es');
    return <Field htmlFor="loc" label="Idioma"><Select id="loc" value={v} onValueChange={setV} options={[{ value: 'es', label: 'Español' }, { value: 'en', label: 'English' }]} /></Field>;
  }
  it('opens and selects an option', async () => {
    render(<Demo />);
    const trigger = screen.getByRole('combobox', { name: 'Idioma' });
    expect(trigger).toHaveTextContent('Español');
    await userEvent.click(trigger);
    await userEvent.click(await screen.findByRole('option', { name: 'English' }));
    expect(trigger).toHaveTextContent('English');
  });
});

describe('Checkbox, Switch, RadioGroup', () => {
  it('checkbox toggles and exposes its label', async () => {
    const onChange = vi.fn();
    render(<Checkbox id="c" label="Acepto" checked={false} onCheckedChange={onChange} />);
    await userEvent.click(screen.getByRole('checkbox', { name: 'Acepto' }));
    expect(onChange).toHaveBeenCalledWith(true);
  });
  it('switch toggles with Space', async () => {
    const onChange = vi.fn();
    render(<Switch id="s" label="Activo" checked={false} onCheckedChange={onChange} />);
    screen.getByRole('switch', { name: 'Activo' }).focus();
    await userEvent.keyboard(' ');
    expect(onChange).toHaveBeenCalledWith(true);
  });
  it('radio group moves with arrows', async () => {
    const onChange = vi.fn();
    render(<RadioGroup aria-label="Acceso" value="sub" onValueChange={onChange} options={[{ value: 'sub', label: 'Subdominio' }, { value: 'own', label: 'Dominio propio' }]} />);
    screen.getByRole('radio', { name: 'Subdominio' }).focus();
    // Radix detecta la flecha en un listener de `document` y mueve el foco en un setTimeout: en jsdom, con
    // `{ArrowDown}` el keyup llega antes que el foco, así que se mantiene la tecla pulsada hasta que Radix reacciona.
    await userEvent.keyboard('{ArrowDown>}');
    await waitFor(() => expect(onChange).toHaveBeenCalledWith('own'));
    await userEvent.keyboard('{/ArrowDown}');
  });
});

describe('ColorField', () => {
  it('accepts hex and offers reset', async () => {
    const onChange = vi.fn(); const onReset = vi.fn();
    render(<Field htmlFor="accent" label="Acento"><ColorField id="accent" value="#5d54e8" onChange={onChange} onReset={onReset} resetLabel="Restablecer" /></Field>);
    const input = screen.getByLabelText('Acento');
    await userEvent.clear(input);
    await userEvent.type(input, '#112233');
    expect(onChange).toHaveBeenLastCalledWith('#112233');
    await userEvent.click(screen.getByRole('button', { name: 'Restablecer' }));
    expect(onReset).toHaveBeenCalled();
  });
});

describe('Textarea', () => {
  it('renders invalid state', async () => {
    const { container } = render(<Field htmlFor="t" label="Notas" error="Demasiado largo"><Textarea id="t" /></Field>);
    expect(screen.getByLabelText('Notas')).toHaveAttribute('aria-invalid', 'true');
    await expectNoA11yViolations(container);
  });
});
