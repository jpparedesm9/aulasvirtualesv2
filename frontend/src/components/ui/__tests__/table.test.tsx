import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expectNoA11yViolations } from '@/test/a11y';
import { Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, TableRowToggle } from '../table';

const abrir = vi.fn();
const tabla = (
  <Table stack>
    <TableHeader><TableRow><TableHead>Nombre</TableHead><TableHead>Correo</TableHead><TableHead>Rol</TableHead></TableRow></TableHeader>
    <TableBody>
      <TableRow interactive onClick={abrir}>
        <TableCell primary>Ana</TableCell><TableCell label="Correo">ana@x.test</TableCell><TableCell label="Rol" detail>Docente</TableCell>
        <TableRowToggle moreLabel="Ver más" lessLabel="Ver menos" />
      </TableRow>
    </TableBody>
  </Table>
);

beforeEach(() => abrir.mockClear());

it('el contenedor con desplazamiento es `relative`: lo absoluto (sr-only) de las celdas no ensancha la página', () => {
  render(tabla);
  const scroller = screen.getByRole('table').closest('div')!;
  expect(scroller).toHaveClass('overflow-x-auto');
  expect(scroller).toHaveClass('relative');
});

it('declara los roles de tabla', () => {
  render(tabla);
  expect(screen.getByRole('table')).toHaveAttribute('data-stack');
  expect(screen.getAllByRole('columnheader')).toHaveLength(3);
  expect(screen.getAllByRole('rowgroup')).toHaveLength(2);
  expect(screen.getByRole('cell', { name: /ana@x\.test/ })).toHaveAttribute('data-label', 'Correo');
  expect(screen.getByRole('cell', { name: 'Ana' })).toHaveAttribute('data-primary');
  expect(screen.getByRole('cell', { name: 'Docente' })).toHaveAttribute('data-detail');
});

it('el botón despliega las celdas de detalle', async () => {
  render(tabla);
  const boton = screen.getByRole('button', { name: 'Ver más' });
  expect(boton).toHaveAttribute('aria-expanded', 'false');
  await userEvent.click(boton);
  expect(boton).toHaveAttribute('aria-expanded', 'true');
  expect(boton).toHaveTextContent('Ver menos');
  expect(screen.getByRole('row', { name: /Ana/ })).toHaveAttribute('data-expanded', 'true');
});

it('el botón «Ver más» se describe con la celda que identifica su fila (con varias filas todos se llaman igual)', () => {
  render(
    <Table stack>
      <TableBody>
        <TableRow><TableCell primary>Ana</TableCell><TableCell label="Rol" detail>Docente</TableCell><TableRowToggle moreLabel="Ver más" lessLabel="Ver menos" /></TableRow>
        <TableRow><TableCell rowHeader>Luis</TableCell><TableCell label="Rol" detail>Estudiante</TableCell><TableRowToggle moreLabel="Ver más" lessLabel="Ver menos" /></TableRow>
      </TableBody>
    </Table>,
  );
  const [ana, luis] = screen.getAllByRole('button', { name: 'Ver más' });
  expect(ana).toHaveAccessibleDescription('Ana');
  expect(luis).toHaveAccessibleDescription('Luis');
});

it('una fila interactiva sigue abriendo con Enter y el botón no la dispara', async () => {
  render(tabla);
  screen.getByRole('row', { name: /Ana/ }).focus();
  await userEvent.keyboard('{Enter}');
  expect(abrir).toHaveBeenCalledTimes(1);
  await userEvent.click(screen.getByRole('button', { name: 'Ver más' }));
  expect(abrir).toHaveBeenCalledTimes(1);
});

it('TableEmpty ocupa la tarjeta entera en modo apilado', () => {
  render(<Table stack><TableBody><TableEmpty colSpan={3}>Sin datos</TableEmpty></TableBody></Table>);
  const celda = screen.getByRole('cell', { name: 'Sin datos' });
  expect(celda).not.toHaveAttribute('data-label');
  expect(celda).toHaveAttribute('data-empty');
});

it('sin stack no añade roles ni atributos', () => {
  const { container } = render(
    <Table>
      <TableHeader><TableRow><TableHead>Nombre</TableHead></TableRow></TableHeader>
      <TableBody><TableRow><TableCell label="Nombre" primary detail>Ana</TableCell><TableRowToggle moreLabel="Ver más" lessLabel="Ver menos" /></TableRow></TableBody>
    </Table>,
  );
  expect(container.querySelector('[role], [data-stack], [data-label], [data-primary], [data-detail], [data-expanded]')).toBeNull();
  expect(screen.queryByRole('button')).toBeNull();
  render(<Table><TableBody><TableEmpty colSpan={1}>Vacío</TableEmpty></TableBody></Table>);
  expect(screen.getByText('Vacío')).not.toHaveAttribute('data-empty');
});

it('axe pasa con y sin stack', async () => {
  const { container, unmount } = render(tabla);
  await expectNoA11yViolations(container);
  unmount();
  const sin = render(<Table><TableBody><TableRow><TableCell>Ana</TableCell></TableRow></TableBody></Table>);
  await expectNoA11yViolations(sin.container);
});

it('rowHeader apilado declara rowheader y conserva los atributos de la celda primaria', () => {
  render(
    <Table stack>
      <TableHeader><TableRow><TableHead>Nombre</TableHead></TableRow></TableHeader>
      <TableBody><TableRow><TableCell primary rowHeader>Ana</TableCell></TableRow></TableBody>
    </Table>,
  );
  const cabecera = screen.getByRole('rowheader', { name: 'Ana' });
  expect(cabecera.tagName).toBe('TH');
  expect(cabecera).toHaveAttribute('scope', 'row');
  expect(cabecera).toHaveAttribute('data-primary');
});

it('rowHeader sin stack es un th scope=row nativo, sin rol explícito', () => {
  render(
    <Table>
      <TableBody><TableRow><TableCell primary rowHeader>Ana</TableCell></TableRow></TableBody>
    </Table>,
  );
  const cabecera = screen.getByRole('rowheader', { name: 'Ana' });
  expect(cabecera.tagName).toBe('TH');
  expect(cabecera).toHaveAttribute('scope', 'row');
  expect(cabecera).not.toHaveAttribute('role');
  expect(cabecera).not.toHaveAttribute('data-primary');
});
