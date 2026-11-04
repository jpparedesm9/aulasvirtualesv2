import { calendarApi } from './api';

function stub(body: unknown = {}) {
  const calls: Array<{ method: string; url: string; body: unknown }> = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    calls.push({ method: String(init?.method ?? 'GET'), url: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return new Response(JSON.stringify(body), { status: 200 });
  });
  return calls;
}

const input = { title: 'Clase', description: 'd', startsAt: '2026-11-03T15:00:00.000Z', durationMinutes: 60, timezone: 'America/Guayaquil', locationKind: 'ONLINE' as const, locationUrl: 'https://zoom.us/j/1' };

describe('calendarApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('reads the range with from, to and the optional course', async () => {
    const calls = stub({ events: [], deadlines: [] });
    await calendarApi.range('2026-11-01T00:00:00Z', '2026-11-30T00:00:00Z', 'c1');
    await calendarApi.range('2026-11-01T00:00:00Z', '2026-11-30T00:00:00Z');
    expect(calls[0]).toMatchObject({ method: 'GET', url: '/bff/tenant/calendar?from=2026-11-01T00%3A00%3A00Z&to=2026-11-30T00%3A00%3A00Z&courseId=c1' });
    expect(calls[1]!.url).toBe('/bff/tenant/calendar?from=2026-11-01T00%3A00%3A00Z&to=2026-11-30T00%3A00%3A00Z');
  });

  it('reads the upcoming events of a course', async () => {
    const calls = stub({ events: [], deadlines: [] });
    await calendarApi.upcoming('c1', 3);
    expect(calls[0]).toMatchObject({ method: 'GET', url: '/bff/tenant/courses/c1/calendar/upcoming?limit=3' });
  });

  it('lists the eligible cohorts of a course and of the institution', async () => {
    const calls = stub([]);
    await calendarApi.eligibleCohorts('c1');
    await calendarApi.eligibleCohorts(null);
    expect(calls[0]).toMatchObject({ method: 'GET', url: '/bff/tenant/calendar/cohorts?courseId=c1' });
    expect(calls[1]).toMatchObject({ method: 'GET', url: '/bff/tenant/calendar/cohorts' });
  });

  it('reads one event', async () => {
    const calls = stub();
    await calendarApi.get('e 1');
    expect(calls[0]).toMatchObject({ method: 'GET', url: '/bff/tenant/events/e%201' });
  });

  it('creates in a course and in the institution', async () => {
    const calls = stub();
    await calendarApi.createInCourse('c1', input);
    await calendarApi.createInInstitution(input);
    expect(calls[0]).toMatchObject({ method: 'POST', url: '/bff/tenant/courses/c1/events', body: input });
    expect(calls[1]).toMatchObject({ method: 'POST', url: '/bff/tenant/events', body: input });
  });

  it('updates partially with PATCH and removes with DELETE', async () => {
    const calls = stub();
    await calendarApi.update('e1', { title: 'Nuevo' });
    await calendarApi.remove('e1');
    expect(calls[0]).toMatchObject({ method: 'PATCH', url: '/bff/tenant/events/e1?scope=THIS', body: { title: 'Nuevo' } });
    expect(calls[1]).toMatchObject({ method: 'DELETE', url: '/bff/tenant/events/e1?scope=THIS' });
  });

  it('sends the scope when editing or removing a whole series', async () => {
    const calls = stub();
    await calendarApi.update('e1', { title: 'Nuevo' }, 'ALL');
    await calendarApi.remove('e1', 'ALL');
    expect(calls[0]).toMatchObject({ method: 'PATCH', url: '/bff/tenant/events/e1?scope=ALL' });
    expect(calls[1]).toMatchObject({ method: 'DELETE', url: '/bff/tenant/events/e1?scope=ALL' });
  });

  it('asks to join the meeting of an event with POST', async () => {
    const calls = stub({ token: 't', role: 'HOST', expiresAt: '2026-11-03T16:15:00Z', title: 'Clase' });
    await expect(calendarApi.join('e 1')).resolves.toMatchObject({ token: 't', role: 'HOST' });
    expect(calls[0]).toMatchObject({ method: 'POST', url: '/bff/tenant/events/e%201/meeting/join' });
  });

  it('builds the .ics href', () => {
    expect(calendarApi.icsHref('e 1')).toBe('/bff/tenant/events/e%201.ics');
    expect(calendarApi.icsHref('e1', 'ALL')).toBe('/bff/tenant/events/e1.ics?scope=ALL');
  });
});

describe('attendance', () => {
  afterEach(() => vi.restoreAllMocks());

  it('answers with PUT and the scope, withdraws with DELETE and lists attendees', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({}));
    await calendarApi.respond('e1', 'GOING', 'ALL');
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/events/e1/attendance?scope=ALL');
    expect(spy.mock.calls[0]![1]).toMatchObject({ method: 'PUT' });
    expect(JSON.parse(String(spy.mock.calls[0]![1]!.body))).toEqual({ status: 'GOING' });
    spy.mockImplementation(async () => new Response(null, { status: 204 }));
    await calendarApi.withdraw('e1', 'THIS');
    expect(String(spy.mock.calls[1]![0])).toBe('/bff/tenant/events/e1/attendance?scope=THIS');
    expect(spy.mock.calls[1]![1]).toMatchObject({ method: 'DELETE' });
    spy.mockImplementation(async () => Response.json({ going: [], notGoing: [], noResponse: 0 }));
    await calendarApi.attendees('e1');
    expect(String(spy.mock.calls[2]![0])).toBe('/bff/tenant/events/e1/attendees');
  });
});

describe('subscription feed', () => {
  afterEach(() => vi.restoreAllMocks());

  it('creates with POST, reads the status with GET and revokes with DELETE on the same route', async () => {
    const calls = stub({ url: 'https://x/api/public/calendar/feed/t.ics', webcalUrl: 'webcal://x/api/public/calendar/feed/t.ics', createdAt: '2026-10-15T12:00:00Z' });
    await calendarApi.createFeed();
    await calendarApi.feedStatus();
    await calendarApi.revokeFeed();
    expect(calls[0]).toMatchObject({ method: 'POST', url: '/bff/tenant/calendar/feed' });
    expect(calls[1]).toMatchObject({ method: 'GET', url: '/bff/tenant/calendar/feed' });
    expect(calls[2]).toMatchObject({ method: 'DELETE', url: '/bff/tenant/calendar/feed' });
  });
});
