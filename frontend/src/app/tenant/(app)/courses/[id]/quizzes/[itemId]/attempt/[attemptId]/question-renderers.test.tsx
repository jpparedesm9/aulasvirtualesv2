import { useState } from 'react';
import type { AttemptQuestion, QuizResponse } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { description, essay, matching, multi, numerical, ordering, q, shortAnswer, trueFalse } from './fixtures';
import { QuestionInput } from './question-renderers';

/** Guarda la respuesta como lo haría la pantalla del intento y registra cada `onChange`. */
function Harness({ question, onChange, disabled }: { question: AttemptQuestion; onChange: (r: QuizResponse | null) => void; disabled?: boolean }) {
  const [response, setResponse] = useState<QuizResponse | null>(question.response ?? null);
  return <QuestionInput question={question} label="Pregunta 1" response={response} disabled={disabled} onChange={(r) => { setResponse(r); onChange(r); }} />;
}

const setup = (question: AttemptQuestion) => {
  const onChange = vi.fn();
  const view = render(<Harness question={question} onChange={onChange} />);
  return { onChange, last: () => onChange.mock.lastCall?.[0], ...view };
};

describe('QuestionInput', () => {
  it('opción única: radios con leyenda, se elige con el teclado y se puede borrar la elección', async () => {
    const { onChange, last } = setup(q());
    const group = screen.getByRole('group', { name: /Elige una respuesta/ });
    const quito = within(group).getByRole('radio', { name: 'Quito' });
    quito.focus();
    await userEvent.keyboard(' ');
    expect(last()).toEqual({ type: 'chosen', optionIds: ['o1'] });
    await userEvent.keyboard('{ArrowDown}');
    expect(last()).toEqual({ type: 'chosen', optionIds: ['o2'] });
    expect(screen.getByRole('radio', { name: 'Guayaquil' })).toBeChecked();
    await userEvent.click(screen.getByRole('button', { name: 'Borrar mi elección' }));
    expect(last()).toBeNull();
    expect(onChange).toHaveBeenCalledTimes(3);
  });

  it('varias respuestas: casillas con leyenda; espacio marca y desmarca', async () => {
    const { last } = setup(multi());
    expect(screen.getByRole('group', { name: /Elige una o más/ })).toBeInTheDocument();
    screen.getByRole('checkbox', { name: 'Dos' }).focus();
    await userEvent.keyboard(' ');
    await userEvent.tab();
    expect(screen.getByRole('checkbox', { name: 'Tres' })).toHaveFocus();
    await userEvent.keyboard(' ');
    expect(last()).toEqual({ type: 'chosen', optionIds: ['o1', 'o2'] });
    await userEvent.tab({ shift: true });
    await userEvent.keyboard(' ');
    expect(last()).toEqual({ type: 'chosen', optionIds: ['o2'] });
    await userEvent.keyboard('{Tab} ');
    expect(last()).toBeNull();
  });

  it('verdadero o falso: dos radios que mandan un booleano', async () => {
    const { last } = setup(trueFalse());
    screen.getByRole('radio', { name: 'Falso' }).focus();
    await userEvent.keyboard(' ');
    expect(last()).toEqual({ type: 'bool', value: false });
    await userEvent.click(screen.getByRole('radio', { name: 'Verdadero' }));
    expect(last()).toEqual({ type: 'bool', value: true });
  });

  it('respuesta corta: un campo de texto; vacío borra la respuesta', async () => {
    const { last } = setup(shortAnswer());
    const input = screen.getByRole('textbox', { name: 'Pregunta 1 Tu respuesta' });
    await userEvent.type(input, 'Lima');
    expect(last()).toEqual({ type: 'text', value: 'Lima' });
    await userEvent.clear(input);
    expect(last()).toBeNull();
  });

  it('numérica: teclado decimal y la ayuda de que la coma es el separador decimal', async () => {
    const { last } = setup(numerical());
    const input = screen.getByRole('textbox', { name: 'Pregunta 1 Tu respuesta' });
    expect(input).toHaveAttribute('inputmode', 'decimal');
    expect(input).toHaveAccessibleDescription(/coma.*separador decimal/i);
    await userEvent.type(input, '3,5');
    expect(last()).toEqual({ type: 'text', value: '3,5' });
  });

  it('emparejar: un selector por enunciado con las respuestas sueltas; sin elegir nada no hay respuesta', async () => {
    const { last } = setup(matching());
    const banana = screen.getByRole('combobox', { name: 'Plátano' });
    expect(within(banana).getAllByRole('option').map((o) => o.textContent)).toEqual(['Elige…', 'Amarillo', 'Rojo', 'Azul']);
    await userEvent.selectOptions(banana, 'Amarillo');
    await userEvent.selectOptions(screen.getByRole('combobox', { name: 'Fresa' }), 'Rojo');
    expect(last()).toEqual({ type: 'matched', pairIdToAnswer: { p1: 'a1', p2: 'a2' } });
    await userEvent.selectOptions(banana, '');
    expect(last()).toEqual({ type: 'matched', pairIdToAnswer: { p2: 'a2' } });
    await userEvent.selectOptions(screen.getByRole('combobox', { name: 'Fresa' }), '');
    expect(last()).toBeNull();
  });

  it('ordenar: «Subir» y «Bajar» con el teclado, el foco sigue al elemento y se anuncia la posición', async () => {
    const { last } = setup(ordering());
    const list = screen.getByRole('list', { name: /Orden/ });
    expect(within(list).getAllByRole('listitem').map((li) => li.textContent)).toEqual([expect.stringContaining('Uno'), expect.stringContaining('Dos'), expect.stringContaining('Tres')]);
    expect(screen.getByRole('button', { name: 'Subir «Uno»' })).toBeDisabled();
    screen.getByRole('button', { name: 'Bajar «Uno»' }).focus();
    await userEvent.keyboard('{Enter}');
    expect(last()).toEqual({ type: 'ordered', itemIds: ['i2', 'i1', 'i3'] });
    expect(screen.getByRole('button', { name: 'Bajar «Uno»' })).toHaveFocus();
    expect(screen.getByRole('status')).toHaveTextContent('«Uno» ahora está en la posición 2 de 3.');
    await userEvent.keyboard('{Enter}');
    expect(last()).toEqual({ type: 'ordered', itemIds: ['i2', 'i3', 'i1'] });
    // Al llegar al final «Bajar» se desactiva: el foco pasa a «Subir» del mismo elemento.
    expect(screen.getByRole('button', { name: 'Subir «Uno»' })).toHaveFocus();
    await userEvent.keyboard('{Enter}');
    expect(last()).toEqual({ type: 'ordered', itemIds: ['i2', 'i1', 'i3'] });
  });

  it('ordenar: con respuesta guardada, muestra ese orden', () => {
    setup(ordering({ response: { type: 'ordered', itemIds: ['i3', 'i1', 'i2'] } }));
    expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual([expect.stringContaining('Tres'), expect.stringContaining('Uno'), expect.stringContaining('Dos')]);
  });

  it('ensayo: área de texto con contador de palabras y los límites', async () => {
    const { last } = setup(essay());
    const area = screen.getByRole('textbox', { name: 'Pregunta 1 Tu respuesta' });
    expect(area).toHaveAccessibleDescription(/Entre 2 y 10 palabras/);
    await userEvent.type(area, 'La planta  usa luz');
    expect(last()).toEqual({ type: 'text', value: 'La planta  usa luz' });
    expect(screen.getByText('4 palabras')).toBeInTheDocument();
  });

  it('descripción: solo el texto, sin nada que responder', () => {
    const { container } = setup(description());
    expect(container).toBeEmptyDOMElement();
  });

  it('desactivado: nada se puede cambiar', () => {
    render(<Harness question={ordering()} onChange={vi.fn()} disabled />);
    screen.getAllByRole('button').forEach((b) => expect(b).toBeDisabled());
  });

  it('todos los tipos son accesibles', async () => {
    const all = [q({ response: { type: 'chosen', optionIds: ['o1'] } }), multi({ position: 2 }), trueFalse({ position: 3 }), shortAnswer({ position: 4 }), numerical({ position: 5 }), matching({ position: 6 }), ordering({ position: 7 }), essay({ position: 8 })];
    const { container } = render(<div>{all.map((x) => <QuestionInput key={x.position} question={x} label={`Pregunta ${x.position}`} response={x.response ?? null} onChange={vi.fn()} />)}</div>);
    // Los campos de texto se distinguen por su pregunta, no solo por «Tu respuesta».
    expect(screen.getAllByRole('textbox').map((x) => x.getAttribute('aria-labelledby')!.split(' ').map((id) => document.getElementById(id)!.textContent).join(' ')))
      .toEqual(['Pregunta 4 Tu respuesta', 'Pregunta 5 Tu respuesta', 'Pregunta 8 Tu respuesta']);
    await expectNoA11yViolations(container);
  });
});
