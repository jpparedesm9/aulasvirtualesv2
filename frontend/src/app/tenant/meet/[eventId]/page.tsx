import { requireSession } from '@/lib/auth/server';
import { MeetRoom } from './meet-room';

/**
 * Sala de la reunión del evento (RealtimeKit), a pantalla completa y sin el menú lateral (fuera de los grupos de rutas con shell, como
 * `unirse`). Exige sesión aquí además del proxy; quién puede entrar y cuándo lo decide el backend al pedir el token (`meeting/join`).
 * El proxy da a `/meet/*` (y solo a ella) la CSP del kit y el permiso de cámara/micrófono.
 */
export default async function MeetPage({ params }: { params: Promise<{ eventId: string }> }) {
  const { eventId } = await params;
  await requireSession(`/meet/${encodeURIComponent(eventId)}`);
  return <MeetRoom eventId={eventId} />;
}
