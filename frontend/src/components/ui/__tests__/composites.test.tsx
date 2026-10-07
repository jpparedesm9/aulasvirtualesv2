import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { AIPanel, Button, CourseCard, EmptyState, Hero, Widget } from '@/components/ui';

describe('EmptyState', () => {
  it('renders title, description and action', async () => {
    const { container } = render(<EmptyState title="Aún no hay dominios" description="Añade tu dominio propio." action={<Button>Añadir dominio</Button>} />);
    expect(screen.getByRole('heading', { name: 'Aún no hay dominios' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('CourseCard', () => {
  it('shows tag, progress and streak', async () => {
    const { container } = render(<CourseCard title="Cálculo" meta="24 lecciones" tag="Matemáticas" cover="iris" progress={62} progressTone="success" streak="🔥 7 días" progressLabel="Progreso" />);
    expect(screen.getByText('Matemáticas')).toBeInTheDocument();
    expect(screen.getByRole('progressbar')).toHaveAttribute('aria-valuenow', '62');
    expect(screen.getByText('🔥 7 días')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('Hero & Widget', () => {
  it('render structure', () => {
    render(<div><Hero eyebrow="Martes" title="Hola, Sofía" subtitle="Te quedan 38 XP" action={<Button>Continuar</Button>} /><Widget title="Actividad" action={<a href="/x">Ver</a>}>Lista</Widget></div>);
    expect(screen.getByRole('heading', { level: 1, name: 'Hola, Sofía' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 2, name: 'Actividad' })).toBeInTheDocument();
  });
});

describe('AIPanel', () => {
  it('sends typed text with Enter and suggestions on click', async () => {
    const onSend = vi.fn();
    const { container } = render(<AIPanel status="en línea" messages={[{ id: '1', role: 'user', text: 'Hola' }, { id: '2', role: 'assistant', text: 'Hola, ¿en qué te ayudo?' }]} suggestions={['Ponme un ejemplo']} onSend={onSend} placeholder="Pregunta a Lumen…" sendLabel="Enviar" />);
    await userEvent.type(screen.getByRole('textbox', { name: 'Pregunta a Lumen…' }), 'Explica límites{Enter}');
    expect(onSend).toHaveBeenCalledWith('Explica límites');
    await userEvent.click(screen.getByRole('button', { name: 'Ponme un ejemplo' }));
    expect(onSend).toHaveBeenCalledWith('Ponme un ejemplo');
    expect(screen.getByRole('log')).toHaveTextContent('Hola, ¿en qué te ayudo?');
    await expectNoA11yViolations(container);
  });
});
