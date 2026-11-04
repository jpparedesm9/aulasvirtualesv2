'use client';
import { useEffect } from 'react';
import { RealtimeKitProvider, useRealtimeKitClient, type LeaveRoomState } from '@cloudflare/realtimekit-react';
import { RtkMeeting } from '@cloudflare/realtimekit-react-ui';
import { MeetLoading } from './meet-loading';

/** Salidas definitivas de la sala. `connected-meeting` (cambio de sala) y `disconnected` (corte de red, el kit reintenta) no lo son; el resto lo resuelve la propia interfaz del kit. */
const FINAL: ReadonlySet<LeaveRoomState> = new Set<LeaveRoomState>(['left', 'ended', 'kicked', 'rejected']);

/**
 * La sala del kit de RealtimeKit (componentes web: solo cliente). Es el ÚNICO archivo que importa el kit y solo se carga con
 * `next/dynamic` y `ssr: false` desde `meet-room.tsx`, para que su peso no entre en el resto de las páginas.
 * `authToken` es el token del participante (credencial: no se registra ni se muestra). `onLeft` se invoca al salir de la sala;
 * `onError` si la sala no pudo arrancar (token rechazado, sin red…).
 */
export default function RtkMeetingRoom({ authToken, onLeft, onError }: { authToken: string; onLeft: () => void; onError: () => void }) {
  const [meeting, initMeeting] = useRealtimeKitClient();

  useEffect(() => {
    // El kit ignora una segunda llamada mientras la primera está en vuelo (React strict mode). Sin registrar el error: puede citar el token.
    initMeeting({ authToken }).catch(() => onError());
  }, [authToken, initMeeting, onError]);

  useEffect(() => {
    if (!meeting) return;
    const onRoomLeft = ({ state }: { state: LeaveRoomState }) => { if (FINAL.has(state)) onLeft(); };
    meeting.self.on('roomLeft', onRoomLeft);
    return () => { meeting.self.removeListener('roomLeft', onRoomLeft); };
  }, [meeting, onLeft]);

  return (
    <RealtimeKitProvider value={meeting} fallback={<MeetLoading />}>
      <RtkMeeting mode="fill" meeting={meeting} showSetupScreen leaveOnUnmount />
    </RealtimeKitProvider>
  );
}
