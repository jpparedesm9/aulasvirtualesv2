import { useState } from 'react';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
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

describe('AlertDialog', () => {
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
    const { container } = render(<ToastProvider><Demo /></ToastProvider>);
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

  it('CommandPalette: muestra el estado vacío', async () => {
    render(<CommandPalette open onOpenChange={vi.fn()} placeholder="Buscar…" emptyLabel="Sin resultados" items={[{ id: 'a', label: 'Uno' }]} />);
    await userEvent.type(screen.getByRole('combobox', { name: 'Buscar…' }), 'zzz');
    expect(screen.getByText('Sin resultados')).toBeInTheDocument();
  });
});
