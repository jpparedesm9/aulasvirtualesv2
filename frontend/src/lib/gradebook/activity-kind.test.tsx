import { render } from '@testing-library/react';
import { ActivityKindIcon, activityHref, activityLabelKey } from './activity-kind';

const iconOf = (kind: Parameters<typeof ActivityKindIcon>[0]['kind']) => render(<ActivityKindIcon kind={kind} />).container.querySelector('svg');

describe('activity-kind', () => {
  it('nombra e ilustra cada tipo de actividad', () => {
    expect(activityLabelKey('ASSIGNMENT')).toBe('task');
    expect(activityLabelKey('QUIZ')).toBe('quiz');
    expect(activityLabelKey('SCORM')).toBe('scorm');
    expect(iconOf('ASSIGNMENT')).toHaveClass('lucide-file-text');
    expect(iconOf('QUIZ')).toHaveClass('lucide-list-checks');
    expect(iconOf('SCORM')).toHaveClass('lucide-package');
    expect(iconOf('SCORM')).toHaveAttribute('aria-hidden', 'true');
  });

  it('la tarea lleva a sus entregas; el cuestionario y el paquete SCORM, a su ítem del aula', () => {
    expect(activityHref('c 1', 'ASSIGNMENT', 'i/1')).toBe('/courses/c%201/assignments/i%2F1');
    expect(activityHref('c1', 'QUIZ', 'i1')).toBe('/courses/c1/learn?item=i1');
    expect(activityHref('c1', 'SCORM', 'i1')).toBe('/courses/c1/learn?item=i1');
  });

  it('un tipo nulo o desconocido se trata como tarea', () => {
    expect(activityLabelKey(null)).toBe('task');
    expect(iconOf(undefined)).toHaveClass('lucide-file-text');
    expect(activityHref('c1', 'OTHER' as never, 'i1')).toBe('/courses/c1/assignments/i1');
  });
});
