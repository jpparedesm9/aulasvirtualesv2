import { bodyProblem } from './validate';

describe('bodyProblem', () => {
  it.each([
    ['Hola **equipo**', null],
    ['si x < y y [enlace](https://example.com) o [ruta](/courses/1)', null],
    ['List<String>', 'html'],
    ['</p>', 'html'],
    ['<https://example.com>', 'html'],
    ['Mira ![captura](/a.png)', 'image'],
    ['![x](javascript:alert(1))', 'image'],
    ['[a](javascript:alert(1))', 'link'],
    ['[a](http://example.com)', 'link'],
    ['[a][ref]', 'link'],
    ['[ref]: https://example.com', 'link'],
  ] as const)('%s ⇒ %s', (body, expected) => {
    expect(bodyProblem(body)).toBe(expected);
  });
});
