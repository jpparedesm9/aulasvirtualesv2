import { useState } from 'react';
import { useRouter } from 'next/navigation';
import { act, render as bareRender, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { AlertDialog, Popover, PopoverContent, PopoverTrigger, Sheet, SheetContent, SheetTrigger, AlertDialogContent, AlertDialogTrigger, Button, CommandPalette, Dialog, DialogContent, DialogTrigger, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, ToastProvider, Tooltip, TooltipProvider, useToast } from '@/components/ui';

describe('Dialog', () => {
  it('opens, moves focus inside, closes with Escape and returns focus to the trigger', async () => {
    render(<Dialog><DialogTrigger asChild><Button>Abrir</Button></DialogTrigger><DialogContent title="Nuevo usuario" description="Rellena los datos" closeLabel="Cerrar"><input aria-label="Nombre" /></DialogContent></Dialog>);
    const trigger = screen.getByRole('button', { name: 'Abrir' });
    await userEvent.click(trigger);
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo usuario' });
    expect(dialog).toHaveAccessibleDescription('Rellena los datos');
    expect(dialog.contains(document.activeElement)).toBe(true);
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(trigger).toHaveFocus();
  });
});

// Muchos diálogos se controlan con `open` desde un botón o una fila (sin `Trigger`): Radix no sabe a quién devolver el foco y lo dejaba en <body>.
describe('Foco al cerrar un diálogo controlado (sin Trigger)', () => {
  const abrir = async (ui: React.ReactElement, role: 'dialog' | 'alertdialog') => {
    render(ui);
    const opener = screen.getByRole('button', { name: 'Abrir' });
    await userEvent.click(opener);
    await screen.findByRole(role);
    return opener;
  };
  const cerrar = async (role: 'dialog' | 'alertdialog', opener: HTMLElement) => {
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole(role)).toBeNull());
    await waitFor(() => expect(opener).toHaveFocus());
  };
  function Controlado({ children }: { children: (props: { open: boolean; onOpenChange: (o: boolean) => void }) => React.ReactNode }) {
    const [open, setOpen] = useState(false);
    return <><Button onClick={() => setOpen(true)}>Abrir</Button>{children({ open, onOpenChange: setOpen })}</>;
  }

  it('Dialog devuelve el foco al botón que lo abrió', async () => {
    const opener = await abrir(<Controlado>{(p) => <Dialog {...p}><DialogContent title="Editar" closeLabel="Cerrar"><input aria-label="Nombre" autoFocus /></DialogContent></Dialog>}</Controlado>, 'dialog');
    await cerrar('dialog', opener);
  });

  it('AlertDialog devuelve el foco al botón que lo abrió', async () => {
    const opener = await abrir(<Controlado>{(p) => <AlertDialog {...p}><AlertDialogContent title="¿Seguro?" confirmLabel="Sí" cancelLabel="No" onConfirm={vi.fn()} /></AlertDialog>}</Controlado>, 'alertdialog');
    await cerrar('alertdialog', opener);
  });

  it('Sheet devuelve el foco al botón que lo abrió', async () => {
    const opener = await abrir(<Controlado>{(p) => <Sheet {...p}><SheetContent title="Menú" closeLabel="Cerrar"><a href="/x">Ir</a></SheetContent></Sheet>}</Controlado>, 'dialog');
    await cerrar('dialog', opener);
  });

  it('respeta el onCloseAutoFocus del llamador: si lo cancela, no mueve el foco', async () => {
    const opener = await abrir(<Controlado>{(p) => <Dialog {...p}><DialogContent title="Editar" closeLabel="Cerrar" onCloseAutoFocus={(e) => e.preventDefault()}><p>Hola</p></DialogContent></Dialog>}</Controlado>, 'dialog');
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await new Promise((r) => setTimeout(r, 50));
    expect(opener).not.toHaveFocus();
  });

  it('no roba el foco si algo ya lo tomó al cerrarse', async () => {
    function Otro() {
      const [open, setOpen] = useState(false);
      return <><Button onClick={() => setOpen(true)}>Abrir</Button><input aria-label="Otro" /><Dialog open={open} onOpenChange={setOpen}><DialogContent title="Editar" closeLabel="Cerrar" onCloseAutoFocus={() => screen.getByLabelText('Otro').focus()}><p>Hola</p></DialogContent></Dialog></>;
    }
    const opener = await abrir(<Otro />, 'dialog');
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await waitFor(() => expect(screen.getByLabelText('Otro')).toHaveFocus());
    expect(opener).not.toHaveFocus();
  });

  it('si quien lo abrió ya no está en la página, no falla y el foco queda en <body>', async () => {
    function Efimero() {
      const [open, setOpen] = useState(false);
      return <>{open ? null : <Button onClick={() => setOpen(true)}>Abrir</Button>}<Dialog open={open} onOpenChange={setOpen}><DialogContent title="Editar" closeLabel="Cerrar"><p>Hola</p></DialogContent></Dialog></>;
    }
    await abrir(<Efimero />, 'dialog');
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(document.body).toHaveFocus();
  });

  it('un diálogo dentro de otro: al cerrar la confirmación el foco vuelve a su botón y al cerrar el diálogo, al primero', async () => {
    function Anidado() {
      const [open, setOpen] = useState(false);
      const [confirm, setConfirm] = useState(false);
      return (
        <>
          <Button onClick={() => setOpen(true)}>Abrir</Button>
          <Dialog open={open} onOpenChange={setOpen}>
            <DialogContent title="Editar" closeLabel="Cerrar">
              <Button onClick={() => setConfirm(true)}>Eliminar</Button>
              <AlertDialog open={confirm} onOpenChange={setConfirm}><AlertDialogContent title="¿Seguro?" confirmLabel="Sí" cancelLabel="No" onConfirm={vi.fn()} /></AlertDialog>
            </DialogContent>
          </Dialog>
        </>
      );
    }
    const opener = await abrir(<Anidado />, 'dialog');
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
    await screen.findByRole('alertdialog');
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() => expect(screen.getByRole('button', { name: 'Eliminar' })).toHaveFocus());
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await waitFor(() => expect(opener).toHaveFocus());
  });
});

describe('AlertDialog', () => {
  it('body se pinta entre la descripción y los botones y queda fuera de aria-describedby', async () => {
    render(<AlertDialog defaultOpen><AlertDialogContent title="¿Eliminar?" description="Elige el alcance" body={<input type="radio" aria-label="Solo este" />} confirmLabel="Sí" cancelLabel="No" onConfirm={vi.fn()} /></AlertDialog>);
    const dialog = await screen.findByRole('alertdialog');
    const described = document.getElementById(dialog.getAttribute('aria-describedby')!)!;
    expect(described).toHaveTextContent('Elige el alcance');
    expect(described.contains(screen.getByRole('radio'))).toBe(false);
    expect(dialog).toContainElement(screen.getByRole('radio'));
  });

  it('confirms with a danger button and awaits onConfirm', async () => {
    const onConfirm = vi.fn().mockResolvedValue(undefined);
    render(<AlertDialog><AlertDialogTrigger asChild><Button>Eliminar</Button></AlertDialogTrigger><AlertDialogContent title="¿Eliminar dominio?" description="No se puede deshacer" confirmLabel="Sí, eliminar" cancelLabel="Cancelar" tone="danger" onConfirm={onConfirm} /></AlertDialog>);
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
    const confirm = await screen.findByRole('button', { name: 'Sí, eliminar' });
    expect(confirm).toHaveAttribute('data-variant', 'danger');
    await userEvent.click(confirm);
    expect(onConfirm).toHaveBeenCalled();
  });
});

describe('DropdownMenu', () => {
  it('opens with keyboard and activates items', async () => {
    const onSelect = vi.fn();
    render(<DropdownMenu><DropdownMenuTrigger asChild><Button>Más</Button></DropdownMenuTrigger><DropdownMenuContent><DropdownMenuItem onSelect={onSelect}>Editar</DropdownMenuItem><DropdownMenuItem tone="danger">Eliminar</DropdownMenuItem></DropdownMenuContent></DropdownMenu>);
    screen.getByRole('button', { name: 'Más' }).focus();
    await userEvent.keyboard('{Enter}');
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Editar' }));
    expect(onSelect).toHaveBeenCalled();
  });
});

describe('Tooltip', () => {
  it('shows content on focus', async () => {
    render(<TooltipProvider><Tooltip content="Ayuda"><Button>?</Button></Tooltip></TooltipProvider>);
    await userEvent.tab();
    expect(await screen.findByRole('tooltip')).toHaveTextContent('Ayuda');
  });
});

describe('Toast', () => {
  function Demo() { const { toast } = useToast(); return <Button onClick={() => toast({ title: 'Guardado', tone: 'success' })}>Guardar</Button>; }
  it('announces a toast', async () => {
    const { container } = bareRender(<ToastProvider><Demo /></ToastProvider>);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Guardado')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('CommandPalette', () => {
  function Demo() {
    const [open, setOpen] = useState(true);
    return <CommandPalette open={open} onOpenChange={setOpen} placeholder="Buscar…" emptyLabel="Sin resultados" items={[{ id: 'users', label: 'Usuarios', group: 'Admin' }, { id: 'theme', label: 'Tema', group: 'Admin' }]} />;
  }
  it('filters items by label', async () => {
    render(<Demo />);
    await userEvent.type(screen.getByRole('combobox', { name: 'Buscar…' }), 'tem');
    expect(screen.getByRole('option', { name: /Tema/ })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: /Usuarios/ })).toBeNull();
  });
});

describe('Overlays: a11y y teclado', () => {
  it('Dialog abierto no tiene violaciones axe y atrapa el foco con Tab', async () => {
    render(<Dialog><DialogTrigger asChild><Button>Abrir</Button></DialogTrigger><DialogContent title="Nuevo" closeLabel="Cerrar"><input aria-label="Nombre" /></DialogContent></Dialog>);
    await userEvent.click(screen.getByRole('button', { name: 'Abrir' }));
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo' });
    await expectNoA11yViolations(dialog);
    for (let i = 0; i < 4; i += 1) {
      await userEvent.tab();
      expect(dialog.contains(document.activeElement)).toBe(true);
    }
  });

  it('AlertDialog abierto no tiene violaciones axe y Cancelar lo cierra', async () => {
    render(<AlertDialog><AlertDialogTrigger asChild><Button>Eliminar</Button></AlertDialogTrigger><AlertDialogContent title="¿Seguro?" description="Irreversible" confirmLabel="Sí" cancelLabel="No" onConfirm={vi.fn()} /></AlertDialog>);
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
    const dialog = await screen.findByRole('alertdialog', { name: '¿Seguro?' });
    await expectNoA11yViolations(dialog);
    await userEvent.click(screen.getByRole('button', { name: 'No' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
  });

  it('Sheet y Popover abren, son accesibles y cierran con Escape', async () => {
    render(<div>
      <Sheet><SheetTrigger asChild><Button>Menú</Button></SheetTrigger><SheetContent title="Navegación" closeLabel="Cerrar"><a href="/x">Inicio</a></SheetContent></Sheet>
      <Popover><PopoverTrigger asChild><Button>Info</Button></PopoverTrigger><PopoverContent>Detalle</PopoverContent></Popover>
    </div>);
    await userEvent.click(screen.getByRole('button', { name: 'Menú' }));
    const sheet = await screen.findByRole('dialog', { name: 'Navegación' });
    await expectNoA11yViolations(sheet);
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await userEvent.click(screen.getByRole('button', { name: 'Info' }));
    expect(await screen.findByText('Detalle')).toBeInTheDocument();
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByText('Detalle')).toBeNull());
  });

  it('DropdownMenu se recorre con flechas y el menú abierto no tiene violaciones axe', async () => {
    const onSelect = vi.fn();
    render(<DropdownMenu><DropdownMenuTrigger asChild><Button>Más</Button></DropdownMenuTrigger><DropdownMenuContent><DropdownMenuItem>Editar</DropdownMenuItem><DropdownMenuItem tone="danger" onSelect={onSelect}>Eliminar</DropdownMenuItem></DropdownMenuContent></DropdownMenu>);
    screen.getByRole('button', { name: 'Más' }).focus();
    await userEvent.keyboard('{Enter}');
    await expectNoA11yViolations(await screen.findByRole('menu'));
    await userEvent.keyboard('{ArrowDown}{Enter}');
    expect(onSelect).toHaveBeenCalled();
  });

  it('CommandPalette: flechas + Enter ejecutan onSelect y cierran', async () => {
    const onSelect = vi.fn();
    const onOpenChange = vi.fn();
    render(<CommandPalette open onOpenChange={onOpenChange} placeholder="Buscar…" emptyLabel="Sin resultados" items={[{ id: 'a', label: 'Uno' }, { id: 'b', label: 'Dos', onSelect }]} />);
    await userEvent.type(screen.getByRole('combobox', { name: 'Buscar…' }), '{ArrowDown}{Enter}');
    expect(onSelect).toHaveBeenCalled();
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  // La paleta se abre desde un botón ajeno (estado controlado, sin `DialogTrigger`): Radix no sabe a quién devolver el foco, así que lo hace el componente.
  it('CommandPalette: al cerrar con Escape devuelve el foco a quien la abrió', async () => {
    function Opener() {
      const [open, setOpen] = useState(false);
      return <><Button onClick={() => setOpen(true)}>Buscar</Button><CommandPalette open={open} onOpenChange={setOpen} placeholder="Buscar páginas…" emptyLabel="Sin resultados" items={[{ id: 'a', label: 'Uno' }]} /></>;
    }
    render(<Opener />);
    const opener = screen.getByRole('button', { name: 'Buscar' });
    await userEvent.click(opener);
    await screen.findByRole('dialog');
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await waitFor(() => expect(opener).toHaveFocus());
  });

  it('CommandPalette: muestra el estado vacío', async () => {
    render(<CommandPalette open onOpenChange={vi.fn()} placeholder="Buscar…" emptyLabel="Sin resultados" items={[{ id: 'a', label: 'Uno' }]} />);
    await userEvent.type(screen.getByRole('combobox', { name: 'Buscar…' }), 'zzz');
    expect(screen.getByText('Sin resultados')).toBeInTheDocument();
  });
});

describe('Toast: ciclo de vida', () => {
  function Demo({ tone }: { tone?: 'success' | 'danger' }) { const { toast } = useToast(); return <Button onClick={() => toast({ title: 'Guardado', tone })}>Guardar</Button>; }

  afterEach(() => { vi.useRealTimers(); });

  it('se cierra solo a los 4 s y se retira del DOM tras el margen de salida', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    bareRender(<ToastProvider><Demo tone="success" /></ToastProvider>);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Guardado')).toBeInTheDocument();
    await act(async () => { await vi.advanceTimersByTimeAsync(4100); });
    await act(async () => { await vi.advanceTimersByTimeAsync(400); });
    expect(screen.queryByText('Guardado')).toBeNull();
  });

  it.each([['success', 'polite'], ['danger', 'assertive']] as const)('el toast %s se anuncia con aria-live=%s', async (tone, live) => {
    bareRender(<ToastProvider><Demo tone={tone} /></ToastProvider>);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await screen.findByText('Guardado');
    // Radix anuncia en una región oculta: `background` → polite, `foreground` → assertive.
    expect(screen.getByRole('status')).toHaveAttribute('aria-live', live);
  });

  it('useToast fuera del provider lanza', () => {
    const spy = vi.spyOn(console, 'error').mockImplementation(() => {});
    function Bad() { useToast(); return null; }
    expect(() => bareRender(<Bad />)).toThrow(/ToastProvider/);
    spy.mockRestore();
  });
});

describe('AlertDialog: confirmación asíncrona', () => {
  function Controlled({ onConfirm, onError }: { onConfirm: () => Promise<void>; onError?: (e: unknown) => void }) {
    const [open, setOpen] = useState(true);
    return (
      <AlertDialog open={open} onOpenChange={setOpen}>
        <AlertDialogContent title="¿Seguro?" confirmLabel="Sí" cancelLabel="No" onError={onError}
          onConfirm={async () => { await onConfirm(); setOpen(false); }} />
      </AlertDialog>
    );
  }

  it('sigue abierto mientras está pendiente (Escape y Cancelar bloqueados) y solo cierra el llamador', async () => {
    let resolve!: () => void;
    const onConfirm = vi.fn(() => new Promise<void>((r) => { resolve = r; }));
    render(<Controlled onConfirm={onConfirm} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Sí' }));
    expect(onConfirm).toHaveBeenCalled();
    await userEvent.keyboard('{Escape}');
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'No' })).toBeDisabled();
    await act(async () => { resolve(); });
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
  });

  it('si onConfirm rechaza, el diálogo sigue abierto y se llama a onError', async () => {
    const boom = new Error('boom');
    const onError = vi.fn();
    render(<Controlled onConfirm={() => Promise.reject(boom)} onError={onError} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Sí' }));
    await waitFor(() => expect(onError).toHaveBeenCalledWith(boom));
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sí' })).toBeEnabled();
  });

  it('la segunda opción va entre Cancelar y la principal, comparte espera y errores, y la principal no se dispara', async () => {
    const boom = new Error('boom');
    const onConfirm = vi.fn();
    const onSecondary = vi.fn(() => Promise.reject(boom));
    const onError = vi.fn();
    render(<AlertDialog defaultOpen><AlertDialogContent title="¿Cómo pagas?" confirmLabel="Principal" cancelLabel="No" secondaryLabel="Otra" onSecondary={onSecondary} onConfirm={onConfirm} onError={onError} /></AlertDialog>);
    expect(screen.getAllByRole('button').map((b) => b.textContent)).toEqual(['No', 'Otra', 'Principal']);
    expect(screen.getByRole('button', { name: 'Otra' })).toHaveAttribute('data-variant', 'secondary');
    await userEvent.click(await screen.findByRole('button', { name: 'Otra' }));
    await waitFor(() => expect(onError).toHaveBeenCalledWith(boom));
    expect(onSecondary).toHaveBeenCalledTimes(1);
    expect(onConfirm).not.toHaveBeenCalled();
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
  });

  it('mientras corre la segunda opción el spinner es el suyo y la principal solo queda deshabilitada (y al revés)', async () => {
    let finish!: () => void;
    const onSecondary = vi.fn(() => new Promise<void>((r) => { finish = r; }));
    const onConfirm = vi.fn(() => new Promise<void>((r) => { finish = r; }));
    render(<AlertDialog defaultOpen><AlertDialogContent title="¿Cómo pagas?" confirmLabel="Principal" cancelLabel="No" secondaryLabel="Otra" onSecondary={onSecondary} onConfirm={onConfirm} /></AlertDialog>);
    await userEvent.click(await screen.findByRole('button', { name: 'Otra' }));
    const other = screen.getByRole('button', { name: 'Otra' });
    const main = screen.getByRole('button', { name: 'Principal' });
    expect(other).toHaveAttribute('data-loading', 'true');
    expect(main).not.toHaveAttribute('data-loading');
    expect(main).toBeDisabled();
    expect(screen.getByRole('button', { name: 'No' })).toBeDisabled();
    await act(async () => { finish(); });
    await waitFor(() => expect(screen.getByRole('button', { name: 'Otra' })).toBeEnabled());
    expect(screen.getByRole('button', { name: 'Otra' })).not.toHaveAttribute('data-loading');
    await userEvent.click(screen.getByRole('button', { name: 'Principal' }));
    expect(screen.getByRole('button', { name: 'Principal' })).toHaveAttribute('data-loading', 'true');
    expect(screen.getByRole('button', { name: 'Otra' })).not.toHaveAttribute('data-loading');
    expect(screen.getByRole('button', { name: 'Otra' })).toBeDisabled();
    await act(async () => { finish(); });
  });

  it('sin segunda opción solo hay Cancelar y la principal', () => {
    render(<AlertDialog defaultOpen><AlertDialogContent title="¿Seguro?" confirmLabel="Sí" cancelLabel="No" onConfirm={vi.fn()} /></AlertDialog>);
    expect(screen.getAllByRole('button').map((b) => b.textContent)).toEqual(['No', 'Sí']);
  });
});

describe('CommandPalette: a11y y navegación', () => {
  it('abierta no tiene violaciones axe', async () => {
    render(<CommandPalette open onOpenChange={vi.fn()} placeholder="Buscar…" emptyLabel="Sin resultados" items={[{ id: 'a', label: 'Uno', group: 'Admin', hint: 'g u' }]} />);
    await expectNoA11yViolations(await screen.findByRole('dialog'));
  });

  it('vacía (sin resultados) tampoco tiene violaciones axe y usa role=status fuera del listbox', async () => {
    render(<CommandPalette open onOpenChange={vi.fn()} placeholder="Buscar…" emptyLabel="Sin resultados" items={[{ id: 'a', label: 'Uno' }]} />);
    await userEvent.type(screen.getByRole('combobox', { name: 'Buscar…' }), 'zzz');
    expect(screen.getByRole('status')).toHaveTextContent('Sin resultados');
    expect(screen.queryByRole('listbox')).toBeNull();
    await expectNoA11yViolations(screen.getByRole('dialog'));
  });

  it('un item con href llama a router.push y cierra', async () => {
    const onOpenChange = vi.fn();
    render(<CommandPalette open onOpenChange={onOpenChange} placeholder="Buscar…" emptyLabel="Sin resultados" items={[{ id: 'a', label: 'Usuarios', href: '/admin/users' }]} />);
    await userEvent.click(screen.getByRole('option', { name: /Usuarios/ }));
    expect(useRouter().push).toHaveBeenCalledWith('/admin/users');
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  it('no deja `active` fuera de rango si los items se reducen', async () => {
    const items = [{ id: 'a', label: 'Uno' }, { id: 'b', label: 'Dos' }, { id: 'c', label: 'Tres' }];
    const { rerender } = render(<CommandPalette open onOpenChange={vi.fn()} placeholder="Buscar…" emptyLabel="Sin resultados" items={items} />);
    await userEvent.type(screen.getByRole('combobox', { name: 'Buscar…' }), '{ArrowDown}{ArrowDown}');
    rerender(<CommandPalette open onOpenChange={vi.fn()} placeholder="Buscar…" emptyLabel="Sin resultados" items={items.slice(0, 1)} />);
    expect(screen.getByRole('option', { name: /Uno/ })).toHaveAttribute('aria-selected', 'true');
  });
});
