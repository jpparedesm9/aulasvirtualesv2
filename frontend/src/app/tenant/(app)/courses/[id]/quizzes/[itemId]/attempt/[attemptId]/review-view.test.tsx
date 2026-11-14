import type { AttemptDto } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, within } from '@/test/render';
import { attempt, description, essay, matching, ordering, q, trueFalse } from './fixtures';
import { ReviewView } from './review-view';

const NOTHING = { marks: false, correctness: false, rightAnswer: false, feedback: false };

/** Lo que el servidor manda tras enviar: la revisión con solo lo que dejan ver sus opciones. */
const submitted = (over: Partial<AttemptDto> = {}) => attempt({
  state: 'GRADED', submittedAt: '2030-05-10T15:20:00.000Z', review: NOTHING, pages: [(over.questions ?? [q()]).map((x) => x.position)], ...over,
});
const renderReview = (a: AttemptDto) => render(<ReviewView courseId="c1" itemId="z1" attempt={a} />);
const question = (n: number) => screen.getByRole('region', { name: new RegExp(`^Pregunta ${n}`) });

describe('ReviewView', () => {
  it('sin nada que mostrar: la respuesta propia, sin nota, sin acierto, sin la correcta ni retroalimentación', async () => {
    const { container } = renderReview(submitted({ questions: [q({ response: { type: 'chosen', optionIds: ['o2'] } })] }));
    expect(screen.getByRole('heading', { level: 1, name: 'Revisión del intento 1' })).toBeInTheDocument();
    expect(screen.getByText('Calificado')).toBeInTheDocument();
    const one = question(1);
    expect(within(one).getByText('Guayaquil').closest('li')).toHaveTextContent('Tu elección');
    expect(within(one).queryByText(/Correcta|Incorrecta/)).toBeNull();
    expect(within(one).queryByText(/Respuesta correcta/)).toBeNull();
    expect(within(one).queryByText(/puntos? de/)).toBeNull();
    expect(screen.queryByText(/Nota/)).toBeNull();
    expect(screen.getByRole('link', { name: 'Volver al cuestionario' })).toHaveAttribute('href', '/courses/c1/learn?item=z1');
    await expectNoA11yViolations(container);
  });

  it('solo la nota: el total y los puntos de cada pregunta', () => {
    renderReview(submitted({
      review: { ...NOTHING, marks: true }, grade: 7.5, maxPoints: 10, rawPoints: 3, rawMax: 4,
      questions: [q({ response: { type: 'chosen', optionIds: ['o1'] }, points: 2 }), trueFalse({ position: 2, response: { type: 'bool', value: true }, points: 1 })],
    }));
    expect(screen.getByText('Nota').nextSibling).toHaveTextContent('7,5 de 10');
    expect(screen.getByText('Puntos').nextSibling).toHaveTextContent('3 de 4');
    expect(within(question(1)).getByText('2 de 2 puntos')).toBeInTheDocument();
    expect(within(question(2)).getByText('Tu respuesta: Verdadero')).toBeInTheDocument();
    expect(within(question(1)).queryByText(/Correcta/)).toBeNull();
  });

  it('todo: acierto con texto (no solo color), la respuesta correcta, retroalimentación y el comentario de quien calificó', async () => {
    const { container } = renderReview(submitted({
      state: 'NEEDS_GRADING', review: { marks: true, correctness: true, rightAnswer: true, feedback: true },
      questions: [
        q({ response: { type: 'chosen', optionIds: ['o2'] }, points: 0, outcome: 'incorrect', rightAnswer: { type: 'chosen', optionIds: ['o1'] }, feedbackMd: 'Guayaquil es el **puerto** principal.', generalFeedbackMd: 'Quito es la capital desde 1830.' }),
        matching({ position: 2, response: { type: 'matched', pairIdToAnswer: { p1: 'a1', p2: 'a3' } }, points: 1, outcome: 'partial', rightAnswer: { type: 'matched', pairIdToAnswer: { p1: 'a1', p2: 'a2' } } }),
        ordering({ position: 3, response: { type: 'ordered', itemIds: ['i1', 'i2', 'i3'] }, points: 2, outcome: 'correct', rightAnswer: { type: 'ordered', itemIds: ['i1', 'i2', 'i3'] } }),
        essay({ position: 4, response: { type: 'text', value: 'La planta usa luz.' }, outcome: 'needsGrading', comment: 'Falta hablar del agua.' }),
        description({ position: 5 }),
      ],
    }));
    expect(screen.getByText('Por calificar', { selector: 'dd' })).toBeInTheDocument();
    const one = question(1);
    expect(within(one).getByText('Incorrecta')).toBeInTheDocument();
    expect(within(one).getByText('Quito').closest('li')).toHaveTextContent('Respuesta correcta');
    expect(within(one).getByText('Guayaquil').closest('li')).toHaveTextContent('Tu elección');
    expect(within(one).getByText('puerto').tagName).toBe('STRONG');
    expect(within(one).getByText('Quito es la capital desde 1830.')).toBeInTheDocument();
    const two = question(2);
    expect(within(two).getByText('Parcialmente correcta')).toBeInTheDocument();
    expect(within(two).getByRole('row', { name: /Fresa/ })).toHaveTextContent(/Fresa.*Azul.*Rojo/);
    expect(within(question(3)).getByText('Correcta')).toBeInTheDocument();
    const four = question(4);
    expect(within(four).getByText('Por calificar')).toBeInTheDocument();
    expect(within(four).getByText('La planta usa luz.')).toBeInTheDocument();
    expect(within(four).getByText('Falta hablar del agua.')).toBeInTheDocument();
    expect(screen.getByText('Lee el texto antes de responder.')).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: /^Pregunta 5/ })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('sin responder: lo dice', () => {
    renderReview(submitted({ questions: [q()] }));
    expect(within(question(1)).getByText('Sin responder')).toBeInTheDocument();
  });
});
