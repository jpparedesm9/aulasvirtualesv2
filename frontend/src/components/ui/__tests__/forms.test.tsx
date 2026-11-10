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

describe('Field wiring (fix round)', () => {
  it('keeps invalid on Input when Field has no error', () => {
    render(<Field htmlFor="a" label="A"><Input id="a" invalid /></Field>);
    expect(screen.getByLabelText('A')).toHaveAttribute('aria-invalid', 'true');
  });
  it('keeps invalid on Textarea when Field has no error', () => {
    render(<Field htmlFor="a" label="A"><Textarea id="a" invalid /></Field>);
    expect(screen.getByLabelText('A')).toHaveAttribute('aria-invalid', 'true');
  });
  it('ColorField with an invalid hex is aria-invalid inside a Field', () => {
    render(<Field htmlFor="c" label="Color"><ColorField id="c" value="#zz" onChange={vi.fn()} /></Field>);
    expect(screen.getByLabelText('Color')).toHaveAttribute('aria-invalid', 'true');
  });
  it('does not set aria-invalid on a valid control without error', () => {
    render(<Field htmlFor="a" label="A"><Input id="a" /></Field>);
    expect(screen.getByLabelText('A')).not.toHaveAttribute('aria-invalid');
  });
  it('required marker: aria-hidden asterisk plus sr-only text', () => {
    render(<Field htmlFor="a" label="Nombre" required requiredLabel="obligatorio"><Input id="a" /></Field>);
    expect(screen.getByLabelText(/Nombre/)).toHaveAttribute('aria-required', 'true');
    expect(screen.getByText('(obligatorio)')).toHaveClass('sr-only');
    expect(screen.getByText('*')).toHaveAttribute('aria-hidden', 'true');
  });
  it('only wires the first element child', () => {
    render(<Field htmlFor="a" label="A" error="mal"><Input id="a" /><span data-testid="extra" /></Field>);
    expect(screen.getByTestId('extra')).not.toHaveAttribute('aria-invalid');
  });
  it('Checkbox and Switch forward aria props to the Radix root', () => {
    render(
      <div>
        <Field htmlFor="c" label="Check" error="Falta"><Checkbox id="c" checked={false} onCheckedChange={vi.fn()} /></Field>
        <Field htmlFor="s" label="Sw" error="Falta"><Switch id="s" checked={false} onCheckedChange={vi.fn()} /></Field>
      </div>,
    );
    expect(screen.getByRole('checkbox')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByRole('checkbox').getAttribute('aria-describedby')).toBe('c-error');
    expect(screen.getByRole('switch')).toHaveAttribute('aria-invalid', 'true');
  });
  it('un grupo horizontal se apila en pantallas estrechas (reflow a 320 px) y pasa a columnas desde sm', () => {
    render(<RadioGroup aria-label="Modo" orientation="horizontal" value="a" onValueChange={vi.fn()} options={[{ value: 'a', label: 'Automático' }, { value: 'b', label: 'Activado' }, { value: 'c', label: 'Desactivado' }]} />);
    const group = screen.getByRole('radiogroup', { name: 'Modo' });
    expect(group).toHaveClass('sm:grid-flow-col', 'sm:auto-cols-fr');
    expect(group).not.toHaveClass('grid-flow-col');
  });
  it('two unnamed RadioGroups do not share ids', () => {
    const opts = [{ value: 'a', label: 'A' }];
    const { container } = render(<div><RadioGroup aria-label="uno" value="a" onValueChange={vi.fn()} options={opts} /><RadioGroup aria-label="dos" value="a" onValueChange={vi.fn()} options={opts} /></div>);
    const ids = Array.from(container.querySelectorAll('[role="radio"]')).map((e) => e.id);
    expect(new Set(ids).size).toBe(2);
  });
});

describe('ColorField draft (fix round)', () => {
  it('reset restores the draft even when the parent value does not change', async () => {
    const onReset = vi.fn();
    render(<Field htmlFor="c" label="Color"><ColorField id="c" value="#5d54e8" onChange={vi.fn()} onReset={onReset} resetLabel="Restablecer" /></Field>);
    const input = screen.getByLabelText('Color');
    await userEvent.clear(input);
    await userEvent.type(input, '#11');
    expect(input).toHaveValue('#11');
    await userEvent.click(screen.getByRole('button', { name: 'Restablecer' }));
    expect(onReset).toHaveBeenCalled();
    expect(input).toHaveValue('#5d54e8');
  });
  it('an invalid draft resyncs on blur', async () => {
    render(<Field htmlFor="c" label="Color"><ColorField id="c" value="#5d54e8" onChange={vi.fn()} /></Field>);
    const input = screen.getByLabelText('Color');
    await userEvent.clear(input);
    await userEvent.type(input, '#11');
    await userEvent.tab();
    expect(input).toHaveValue('#5d54e8');
  });
  it('resyncs when the parent changes value and paints the swatch', () => {
    const { rerender, container } = render(<ColorField value="#112233" onChange={vi.fn()} aria-label="hex" />);
    const swatch = () => container.querySelector('label') as HTMLElement;
    expect(swatch().style.background).toMatch(/rgb\(17, 34, 51\)|#112233/i);
    rerender(<ColorField value="#445566" onChange={vi.fn()} aria-label="hex" />);
    expect(screen.getByLabelText('hex')).toHaveValue('#445566');
    expect(swatch().style.background).toMatch(/rgb\(68, 85, 102\)|#445566/i);
  });
});

describe('Keyboard and a11y coverage (fix round)', () => {
  it('Select is operable by keyboard', async () => {
    function Demo() {
      const [v, setV] = useState('es');
      return <Field htmlFor="loc" label="Idioma"><Select id="loc" value={v} onValueChange={setV} options={[{ value: 'es', label: 'Español' }, { value: 'en', label: 'English' }]} /></Field>;
    }
    render(<Demo />);
    const trigger = screen.getByRole('combobox', { name: 'Idioma' });
    trigger.focus();
    await userEvent.keyboard('{Enter}');
    await screen.findByRole('listbox');
    await userEvent.keyboard('{ArrowDown}');
    await userEvent.keyboard('{Enter}');
    await waitFor(() => expect(trigger).toHaveTextContent('English'));
  });
  it('Checkbox toggles with Space', async () => {
    const onChange = vi.fn();
    render(<Checkbox id="c" label="Acepto" checked={false} onCheckedChange={onChange} />);
    screen.getByRole('checkbox', { name: 'Acepto' }).focus();
    await userEvent.keyboard(' ');
    expect(onChange).toHaveBeenCalledWith(true);
  });
  it('has no a11y violations (select, checkbox, switch, radio, password, color)', async () => {
    const noop = vi.fn();
    const { container } = render(
      <div>
        <Field htmlFor="s1" label="Idioma"><Select id="s1" value="es" onValueChange={noop} options={[{ value: 'es', label: 'Español' }]} /></Field>
        <Checkbox id="k1" label="Acepto" description="Los términos" checked={false} onCheckedChange={noop} />
        <Switch id="w1" label="Activo" checked onCheckedChange={noop} />
        <RadioGroup aria-label="Acceso" name="acc" value="a" onValueChange={noop} options={[{ value: 'a', label: 'A', description: 'Desc' }, { value: 'b', label: 'B' }]} />
        <Field htmlFor="p1" label="Contraseña"><PasswordInput id="p1" showLabel="Mostrar" hideLabel="Ocultar" /></Field>
        <Field htmlFor="c1" label="Color"><ColorField id="c1" value="#5d54e8" onChange={noop} onReset={noop} /></Field>
      </div>,
    );
    await expectNoA11yViolations(container);
  });
});
