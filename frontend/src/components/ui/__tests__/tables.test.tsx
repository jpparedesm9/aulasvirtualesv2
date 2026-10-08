import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Breadcrumbs, KeyValue, Pagination, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';

describe('Table', () => {
  it('renders header, rows and empty state', async () => {
    const { container, rerender } = render(
      <Table><TableHeader><TableRow><TableHead>Nombre</TableHead><TableHead>Estado</TableHead></TableRow></TableHeader>
        <TableBody><TableRow interactive><TableCell>Ana</TableCell><TableCell>Activa</TableCell></TableRow></TableBody></Table>,
    );
    expect(screen.getByRole('columnheader', { name: 'Nombre' })).toBeInTheDocument();
    expect(screen.getByRole('row', { name: /Ana/ })).toHaveAttribute('data-interactive', 'true');
    await expectNoA11yViolations(container);
    rerender(<Table><TableBody><TableEmpty colSpan={2}>Sin usuarios</TableEmpty></TableBody></Table>);
    expect(screen.getByText('Sin usuarios')).toBeInTheDocument();
  });
});

describe('Pagination', () => {
  const labels = { previous: 'Anterior', next: 'Siguiente', status: (f: number, t: number, n: number) => `${f}–${t} de ${n}` };
  it('reports range and navigates', async () => {
    const onPageChange = vi.fn();
    render(<Pagination page={1} size={50} total={120} onPageChange={onPageChange} labels={labels} />);
    expect(screen.getByText('51–100 de 120')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    expect(onPageChange).toHaveBeenCalledWith(2);
    await userEvent.click(screen.getByRole('button', { name: 'Anterior' }));
    expect(onPageChange).toHaveBeenCalledWith(0);
  });
  it('disables next on the last page', () => {
    render(<Pagination page={2} size={50} total={120} onPageChange={vi.fn()} labels={labels} />);
    expect(screen.getByRole('button', { name: 'Siguiente' })).toBeDisabled();
  });
});

describe('Tabs & Breadcrumbs & KeyValue', () => {
  it('la lista de pestañas hace scroll horizontal propio sin ensanchar la página', () => {
    render(<Tabs defaultValue="a"><TabsList aria-label="Secciones"><TabsTrigger value="a">Catálogo</TabsTrigger><TabsTrigger value="b">Tokens</TabsTrigger></TabsList></Tabs>);
    const list = screen.getByRole('tablist');
    expect(list).toHaveClass('overflow-x-auto', 'max-w-full');
    expect(screen.getByRole('tab', { name: 'Tokens' })).toHaveClass('shrink-0', 'whitespace-nowrap');
  });
  it('tabs switch with arrow keys', async () => {
    render(<Tabs defaultValue="a"><TabsList aria-label="Secciones"><TabsTrigger value="a">Catálogo</TabsTrigger><TabsTrigger value="b">Tokens</TabsTrigger></TabsList><TabsContent value="a">A</TabsContent><TabsContent value="b">B</TabsContent></Tabs>);
    screen.getByRole('tab', { name: 'Catálogo' }).focus();
    await userEvent.keyboard('{ArrowRight}');
    expect(screen.getByRole('tab', { name: 'Tokens' })).toHaveAttribute('aria-selected', 'true');
  });
  it('breadcrumbs mark the current page', () => {
    render(<Breadcrumbs ariaLabel="Ruta" items={[{ label: 'Admin', href: '/admin' }, { label: 'Usuarios' }]} />);
    expect(screen.getByRole('navigation', { name: 'Ruta' })).toBeInTheDocument();
    expect(screen.getByText('Usuarios')).toHaveAttribute('aria-current', 'page');
  });
  it('key-value renders a description list', () => {
    render(<KeyValue items={[{ label: 'Slug', value: 'demo' }]} />);
    expect(screen.getByRole('term')).toHaveTextContent('Slug');
    expect(screen.getByRole('definition')).toHaveTextContent('demo');
  });
});

describe('Navegación: axe', () => {
  it('Tabs, Breadcrumbs, KeyValue y Pagination no tienen violaciones', async () => {
    const labels = { previous: 'Anterior', next: 'Siguiente', status: (f: number, t: number, n: number) => `${f}–${t} de ${n}` };
    const { container } = render(<div>
      <Tabs defaultValue="a"><TabsList aria-label="Secciones"><TabsTrigger value="a">Catálogo</TabsTrigger><TabsTrigger value="b">Tokens</TabsTrigger></TabsList><TabsContent value="a">A</TabsContent><TabsContent value="b">B</TabsContent></Tabs>
      <Breadcrumbs ariaLabel="Ruta" items={[{ label: 'Admin', href: '/admin' }, { label: 'Usuarios' }]} />
      <KeyValue columns={2} items={[{ label: 'Slug', value: 'demo' }]} />
      <Pagination page={0} size={10} total={0} onPageChange={vi.fn()} labels={labels} />
    </div>);
    await expectNoA11yViolations(container);
  });
});

describe('TableRow interactivo y selección', () => {
  it('una fila interactive es enfocable y Enter/Espacio disparan onClick', async () => {
    const onClick = vi.fn();
    render(<Table><TableBody><TableRow interactive onClick={onClick}><TableCell>Ana</TableCell></TableRow></TableBody></Table>);
    await userEvent.tab();
    const row = screen.getByRole('row', { name: /Ana/ });
    expect(row).toHaveFocus();
    await userEvent.keyboard('{Enter}');
    await userEvent.keyboard(' ');
    expect(onClick).toHaveBeenCalledTimes(2);
  });

  it('una fila no interactive no es enfocable', () => {
    render(<Table><TableBody><TableRow><TableCell>Ana</TableCell></TableRow></TableBody></Table>);
    expect(screen.getByRole('row')).not.toHaveAttribute('tabindex');
  });

  it('selected usa data-selected y no emite aria-selected', () => {
    render(<Table><TableBody><TableRow selected><TableCell>Ana</TableCell></TableRow><TableRow selected={false}><TableCell>Luis</TableCell></TableRow></TableBody></Table>);
    const [a, l] = screen.getAllByRole('row');
    expect(a).toHaveAttribute('data-selected', 'true');
    expect(a).not.toHaveAttribute('aria-selected');
    expect(l).not.toHaveAttribute('data-selected');
    expect(l).not.toHaveAttribute('aria-selected');
  });
});

describe('Pagination: accesibilidad', () => {
  const labels = { previous: 'Anterior', next: 'Siguiente', status: (f: number, t: number, n: number) => `${f}–${t} de ${n}` };
  it('previous está deshabilitado en la página 0', () => {
    render(<Pagination page={0} size={50} total={120} onPageChange={vi.fn()} labels={labels} />);
    expect(screen.getByRole('button', { name: 'Anterior' })).toBeDisabled();
  });
  it('el nav tiene nombre propio (con fallback) y el estado es una región viva', () => {
    const { rerender } = render(<Pagination page={0} size={50} total={120} onPageChange={vi.fn()} labels={labels} />);
    expect(screen.getByRole('navigation', { name: 'Paginación' })).toBeInTheDocument();
    expect(screen.getByText('1–50 de 120')).toHaveAttribute('aria-live', 'polite');
    rerender(<Pagination page={0} size={50} total={120} onPageChange={vi.fn()} labels={{ ...labels, navigation: 'Usuarios' }} />);
    expect(screen.getByRole('navigation', { name: 'Usuarios' })).toBeInTheDocument();
  });
});
