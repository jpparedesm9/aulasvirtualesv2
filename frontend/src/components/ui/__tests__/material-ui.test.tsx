import { useState } from 'react';
import { CollapsibleSection, InlineEditableText, QuotaBar, quotaTone } from '@/components/ui';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

describe('QuotaBar', () => {
  it('exposes a labelled meter with value text', async () => {
    const { container } = render(<QuotaBar label="Espacio de archivos" value={1} max={5} valueText="1 GB de 5 GB" statusText="Casi lleno" />);
    const bar = screen.getByRole('meter', { name: 'Espacio de archivos' });
    expect(bar).toHaveAttribute('aria-valuetext', '1 GB de 5 GB');
    expect(bar).toHaveAttribute('aria-valuemin', '0');
    expect(bar).toHaveAttribute('aria-valuemax', '5');
    expect(bar).toHaveAttribute('aria-valuenow', '1');
    await expectNoA11yViolations(container);
  });

  it('changes tone at 80 % and 100 %', () => {
    expect(quotaTone(1, 5)).toBe('ok');
    expect(quotaTone(3.9, 5)).toBe('ok');
    expect(quotaTone(4, 5)).toBe('warning');
    expect(quotaTone(5, 5)).toBe('danger');
    expect(quotaTone(6, 5)).toBe('danger');
    expect(quotaTone(1, 0)).toBe('danger');
    expect(quotaTone(1, 10, 0.1)).toBe('warning');
  });

  it('does not rely on color alone: shows a status text for warning and danger', async () => {
    const { container, rerender } = render(<QuotaBar label="Espacio" value={4.3} max={5} valueText="4,3 GB de 5 GB" statusText="Casi lleno" />);
    expect(screen.getByText('Casi lleno')).toBeInTheDocument();
    expect(container.firstElementChild).toHaveAttribute('data-tone', 'warning');
    rerender(<QuotaBar label="Espacio" value={5} max={5} valueText="5 GB de 5 GB" statusText="Cuota alcanzada" />);
    expect(screen.getByText('Cuota alcanzada')).toBeInTheDocument();
    expect(container.firstElementChild).toHaveAttribute('data-tone', 'danger');
    await expectNoA11yViolations(container);
  });

  it('hides the status text while the usage is fine', () => {
    render(<QuotaBar label="Espacio" value={1} max={5} valueText="1 GB de 5 GB" statusText="Casi lleno" />);
    expect(screen.queryByText('Casi lleno')).not.toBeInTheDocument();
  });

  it('keeps a numeric non-degenerate range when max is 0 and guards NaN', () => {
    const { rerender } = render(<QuotaBar label="Espacio" value={0} max={0} valueText="0 de 0" statusText="Sin espacio" />);
    const meter = screen.getByRole('meter');
    expect(meter).toHaveAttribute('aria-valuenow', '0');
    expect(meter).toHaveAttribute('aria-valuemax', '1');
    expect(screen.getByText('Sin espacio')).toBeInTheDocument();
    rerender(<QuotaBar label="Espacio" value={Number.NaN} max={5} valueText="?" statusText="x" />);
    expect(screen.getByRole('meter')).toHaveAttribute('aria-valuenow', '0');
  });

  it('shows an icon next to the status text so the warning never depends on color', () => {
    const { container } = render(<QuotaBar label="Espacio" value={4.5} max={5} valueText="4,5 de 5" statusText="Casi lleno" />);
    const status = screen.getByText('Casi lleno');
    expect(status.querySelector('svg')).not.toBeNull();
    expect(container.firstElementChild).toHaveAttribute('data-tone', 'warning');
  });

  it('clamps the width and the announced value to the limit', () => {
    render(<QuotaBar label="Espacio" value={9} max={5} valueText="9 de 5" statusText="Cuota alcanzada" />);
    expect(screen.getByRole('meter')).toHaveAttribute('aria-valuenow', '5');
  });
});

function Editable({ onSave, savingLabel = 'Guardando…', errorLabel = 'No se pudo guardar el título.' }: { onSave: (v: string) => Promise<void>; savingLabel?: string; errorLabel?: string }) {
  const [value, setValue] = useState('Unidad 1');
  return <InlineEditableText value={value} editLabel={`Renombrar «${value}»`} inputLabel="Título" onSave={async (v) => { await onSave(v); setValue(v); }} savingLabel={savingLabel} errorLabel={errorLabel} />;
}

describe('InlineEditableText', () => {
  it('renames with Enter and returns focus to the trigger', async () => {
    const onSave = vi.fn(async () => {});
    const { container } = render(<Editable onSave={onSave} />);
    await expectNoA11yViolations(container);
    expect(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }).className).toContain('h-control-sm');
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    const input = screen.getByRole('textbox', { name: 'Título' });
    expect(input).toHaveFocus();
    expect(input.className).toContain('h-control-sm');
    await userEvent.clear(input);
    await userEvent.type(input, 'Bienvenida{Enter}');
    expect(onSave).toHaveBeenCalledWith('Bienvenida');
    await waitFor(() => expect(screen.getByRole('button', { name: 'Renombrar «Bienvenida»' })).toHaveFocus());
  });

  it('Escape cancels and empty or unchanged values are not saved', async () => {
    const onSave = vi.fn(async () => {});
    render(<Editable onSave={onSave} />);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Título' }), ' cambio{Escape}');
    expect(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' })).toHaveFocus();
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.clear(screen.getByRole('textbox', { name: 'Título' }));
    await userEvent.keyboard('{Enter}');
    expect(onSave).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.keyboard('{Enter}');
    expect(onSave).not.toHaveBeenCalled();
  });

  it('saves on blur only when the value changed', async () => {
    const onSave = vi.fn(async () => {});
    render(<><Editable onSave={onSave} /><button type="button">Otro</button></>);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.tab();
    expect(onSave).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Título' }), ' b');
    await userEvent.click(screen.getByRole('button', { name: 'Otro' }));
    expect(onSave).toHaveBeenCalledExactlyOnceWith('Unidad 1 b');
  });

  it('trims the saved value', async () => {
    const onSave = vi.fn(async () => {});
    render(<Editable onSave={onSave} />);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Título' }), '  nueva  {Enter}');
    expect(onSave).toHaveBeenCalledWith('Unidad 1  nueva');
  });

  it('keeps the field focused (readOnly + aria-busy, never disabled) while saving', async () => {
    let finish!: () => void;
    const onSave = vi.fn(() => new Promise<void>((resolve) => { finish = resolve; }));
    render(<Editable onSave={onSave} savingLabel="Guardando…" />);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Título' }), ' x{Enter}');
    const input = screen.getByRole('textbox', { name: 'Título' });
    expect(input).not.toBeDisabled();
    expect(input).toHaveAttribute('readonly');
    expect(input).toHaveAttribute('aria-busy', 'true');
    expect(input).toHaveFocus();
    expect(screen.getByText('Guardando…')).toBeInTheDocument();
    finish();
    await waitFor(() => expect(screen.getByRole('button', { name: 'Renombrar «Unidad 1 x»' })).toHaveFocus());
  });

  it('keeps editing, the edited value and the focus when saving fails, and allows retry or cancel', async () => {
    const onSave = vi.fn(async () => { throw new Error('409'); });
    const { container } = render(<Editable onSave={onSave} errorLabel="No se pudo guardar el título." />);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Título' }), ' bis{Enter}');
    const input = await screen.findByRole('textbox', { name: 'Título' });
    await waitFor(() => expect(input).toHaveFocus());
    expect(input).not.toHaveAttribute('readonly');
    expect(input).toHaveValue('Unidad 1 bis');
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByRole('alert')).toHaveTextContent('No se pudo guardar el título.');
    expect(input).toHaveAccessibleDescription('No se pudo guardar el título.');
    await expectNoA11yViolations(container);
    // reintentar
    await userEvent.keyboard('{Enter}');
    await waitFor(() => expect(onSave).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.getByRole('textbox', { name: 'Título' })).toHaveFocus());
    // cancelar
    await userEvent.keyboard('{Escape}');
    expect(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' })).toHaveFocus();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('does not save whitespace-only titles', async () => {
    const onSave = vi.fn(async () => {});
    render(<Editable onSave={onSave} />);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.clear(screen.getByRole('textbox', { name: 'Título' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Título' }), '   {Enter}');
    expect(onSave).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' })).toBeInTheDocument();
  });

  it('does not retry on blur after a failed save with the same value', async () => {
    const onSave = vi.fn(async () => { throw new Error('500'); });
    render(<><Editable onSave={onSave} /><button type="button">Otro</button></>);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Título' }), ' z{Enter}');
    await screen.findByRole('alert');
    expect(onSave).toHaveBeenCalledTimes(1);
    await userEvent.click(screen.getByRole('button', { name: 'Otro' }));
    expect(onSave).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('textbox', { name: 'Título' })).toHaveValue('Unidad 1 z');
    expect(screen.getByRole('alert')).toBeInTheDocument();
  });

  it('ignores Enter while an IME composition is in progress', async () => {
    const onSave = vi.fn(async () => {});
    render(<Editable onSave={onSave} />);
    await userEvent.click(screen.getByRole('button', { name: 'Renombrar «Unidad 1»' }));
    const input = screen.getByRole('textbox', { name: 'Título' });
    await userEvent.type(input, ' z');
    fireEvent.keyDown(input, { key: 'Enter', isComposing: true });
    expect(onSave).not.toHaveBeenCalled();
    await userEvent.keyboard('{Enter}');
    expect(onSave).toHaveBeenCalledTimes(1);
  });

  it('keeps the pencil visible on touch devices and the trigger at least 24 px tall', () => {
    render(<Editable onSave={async () => {}} />);
    const trigger = screen.getByRole('button', { name: 'Renombrar «Unidad 1»' });
    expect(trigger.className).toContain('h-control-sm');
    expect(trigger.querySelector('svg')?.getAttribute('class')).toContain('[@media(hover:none)]:opacity-100');
  });

  it('does not offer editing when disabled', () => {
    render(<InlineEditableText value="Fija" editLabel="Fija" inputLabel="Título" savingLabel="Guardando…" errorLabel="Error" onSave={() => {}} disabled />);
    expect(screen.getByRole('button', { name: 'Fija' })).toBeDisabled();
  });
});

describe('CollapsibleSection', () => {
  it('toggles a labelled region and hides closed content from assistive tech', async () => {
    const { container } = render(<CollapsibleSection title="Unidad 1" meta="3 elementos"><p>Lectura</p></CollapsibleSection>);
    const toggle = screen.getByRole('button', { name: 'Unidad 1' });
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(toggle).toHaveAttribute('aria-controls', screen.getByRole('region', { name: 'Unidad 1' }).id);
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByText('Lectura').closest('[inert]')).not.toBeNull();
    await expectNoA11yViolations(container);
  });

  it('toggles with the keyboard and starts closed with defaultOpen=false', async () => {
    const onOpenChange = vi.fn();
    render(<CollapsibleSection title="Plegada" defaultOpen={false} onOpenChange={onOpenChange}><p>Oculto</p></CollapsibleSection>);
    const toggle = screen.getByRole('button', { name: 'Plegada' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    toggle.focus();
    await userEvent.keyboard('{Enter}');
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    await userEvent.keyboard(' ');
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(onOpenChange).toHaveBeenNthCalledWith(1, true);
    expect(onOpenChange).toHaveBeenNthCalledWith(2, false);
  });

  it('can be controlled and renders the heading at the requested level', async () => {
    function Controlled() {
      const [open, setOpen] = useState(false);
      return <CollapsibleSection title="Controlada" open={open} onOpenChange={setOpen} headingLevel={2}><p>Dentro</p></CollapsibleSection>;
    }
    render(<Controlled />);
    expect(screen.getByRole('heading', { level: 2, name: 'Controlada' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Controlada' }));
    expect(screen.getByRole('button', { name: 'Controlada' })).toHaveAttribute('aria-expanded', 'true');
  });

  it('keeps actions outside the toggle button', async () => {
    const onAction = vi.fn();
    render(<CollapsibleSection title="Con acciones" actions={<button type="button" onClick={onAction}>Añadir</button>}><p>x</p></CollapsibleSection>);
    await userEvent.click(screen.getByRole('button', { name: 'Añadir' }));
    expect(onAction).toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Con acciones' })).toHaveAttribute('aria-expanded', 'true');
  });
});
