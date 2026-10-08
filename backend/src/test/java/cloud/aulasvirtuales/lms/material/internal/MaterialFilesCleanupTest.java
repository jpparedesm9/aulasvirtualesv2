package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** Si crear el ítem falla tras completar la subida y además falla la limpieza, el error original llega al cliente y la limpieza deja rastro. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialFilesCleanupTest extends MaterialFlowSupport {

    @MockitoSpyBean Assets assets;

    @Test
    void aFailedCleanupIsLoggedAndDoesNotHideTheOriginalError() {
        String s = section("Limpieza");
        String asset = ticket(teacher, "a.pdf", "application/pdf", 4);
        storage.put(key(asset), "application/pdf", new byte[4]);
        // la sección desaparece justo después de completar la subida: crear el ítem falla con 404...
        doAnswer(inv -> {
            Object view = inv.callRealMethod();
            assertThat(api.delete(teacher, "/api/tenant/sections/" + s)).hasStatus(204);
            return view;
        }).when(assets).complete(any(UUID.class));
        // ...y la limpieza del asset sin ítem también falla
        doThrow(new IllegalStateException("fallo simulado")).when(assets).delete(any(UUID.class));

        Logger logger = (Logger) LoggerFactory.getLogger(MaterialService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThat(createFile(teacher, s, asset, "A")).hasStatus(404);
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).contains("No se pudo descartar el asset " + asset).contains("fallo simulado");
        });
    }

    /**
     * Doble envío del mismo assetId: ambos pasan la comprobación previa; el segundo termina cuando el primero ya está adjunto y otro
     * competidor ha rebasado la cuota. Debe ser un 409 controlado (no un 500 por borrar un asset referenciado) y el adjunto sigue intacto.
     */
    @Test
    void resubmittingAnAttachedAssetIsAConflictEvenWhenTheQuotaIsExceeded() {
        setQuota(10L, null);
        String s = section("Doble envío");
        String a = ticket(teacher, "a.pdf", "application/pdf", 6);
        storage.put(key(a), "application/pdf", new byte[6]);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(inv -> {
            Object view = inv.callRealMethod();
            if (first.getAndSet(false)) {
                // el otro envío gana la carrera (en otro hilo: la petición limpia el contexto de tenant del hilo que la ejecuta)
                int status = CompletableFuture.supplyAsync(() -> createFile(teacher, s, a, "A").getResponse().getStatus()).join();
                assertThat(status).isEqualTo(201);
                tenantSql(jdbc -> jdbc.update("""
                        INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                        VALUES (?, ?, ?, 'application/pdf', 6, 'x.pdf', 'PRIVATE', 'READY', 'COURSE_MATERIAL')""",
                        UUID.randomUUID(), t.tenantId(), "k/" + UUID.randomUUID()));      // y un competidor deja el uso en 12 > 10
            }
            return view;
        }).when(assets).complete(any(UUID.class));

        var r = createFile(teacher, s, a, "Otra vez");
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
        // nunca se intenta borrar un asset ya adjunto (aunque la FK haría fallar el borrado, el intento no debe ocurrir)
        verify(assets, never()).delete(UUID.fromString(a));
        assertThat(storage.exists(key(a))).isTrue();
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items.length()").isEqualTo(1);
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].file.assetId").isEqualTo(a);
    }
}
