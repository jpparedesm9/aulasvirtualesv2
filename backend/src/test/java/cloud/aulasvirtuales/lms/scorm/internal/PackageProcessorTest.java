package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.scorm.ScormTestZips;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.Claim;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.ScoRow;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.Manifest;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ManifestNode;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScoKind;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScormVersion;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * El trabajo de fondo: del {@code .zip} conservado a los archivos bajo {@code t/<tenant>/scorm/<id>/}, el árbol de módulos y el estado
 * del paquete; los fallos borran lo escrito y guardan el motivo, y el temporal se borra siempre.
 */
class PackageProcessorTest extends ScormTestSupport {

    @Autowired PackageProcessor processor;
    @Autowired ScormProperties props;

    @AfterEach
    void restoreStorage() {
        storage.failPuts(false);
        storage.failPutsWith(null);
        storage.onNextRead(null);
    }

    private void process(UUID pkg) {
        asTenant(() -> {
            processor.process(pkg);
            return null;
        });
    }

    @Test
    void extractsEveryFileUnderThePackagePrefixAndMarksReady() {
        UUID item = scormItem();
        UUID pkg = newPackage(item, ScormTestZips.zip("una-12"), true);
        assertThat(row(pkg).status()).isEqualTo("PROCESSING");

        assertThat(asTenant(() -> jobs.processPending(Instant.now()))).isEqualTo(1);

        assertThat(filesOf(pkg)).containsExactlyInAnyOrder(prefix(pkg) + "imsmanifest.xml", prefix(pkg) + "index.html");
        assertThat(storage.contentType(prefix(pkg) + "index.html")).isEqualTo("text/html");
        long expectedBytes = 0;
        for (String f : ScormTestZips.files("una-12")) expectedBytes += size(ScormTestZips.folder("una-12").resolve(f));
        assertThat(storage.bytes(prefix(pkg) + "index.html")).isEqualTo(read(ScormTestZips.folder("una-12").resolve("index.html")));

        PackageRow r = row(pkg);
        assertThat(r.status()).isEqualTo("READY");
        assertThat(r.version()).isEqualTo(ScormVersion.V12);
        assertThat(r.current()).isTrue();
        assertThat(r.title()).isEqualTo("Una lección 1.2");
        assertThat(r.fileCount()).isEqualTo(2);
        assertThat(r.unzippedBytes()).isEqualTo(expectedBytes);
        assertThat(r.readyAt()).isNotNull();
        assertThat(r.failureReason()).isNull();

        List<ScoRow> scos = asTenant(() -> packages.scos(pkg));
        assertThat(scos).hasSize(1);
        assertThat(scos.get(0).identifier()).isEqualTo("I1");
        assertThat(scos.get(0).kind()).isEqualTo(ScoKind.SCO);
        assertThat(scos.get(0).href()).isEqualTo("index.html");
        assertThat(scos.get(0).launchData()).isEqualTo("modo=a");
        assertThat(scos.get(0).masteryScore()).isEqualByComparingTo("80");

        // el .zip se conserva como asset READY
        assertThat(one(String.class, "SELECT status FROM asset WHERE id = ?", r.assetId())).isEqualTo("READY");
        assertThat(storage.exists(zipKey(r.assetId()))).isTrue();
        // nada más que procesar
        assertThat(asTenant(() -> jobs.processPending(Instant.now()))).isZero();
    }

    @Test
    void rootFolderIsStrippedOnExtraction() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("carpeta-raiz-2004"), true);
        process(pkg);

        assertThat(filesOf(pkg)).containsExactlyInAnyOrder(prefix(pkg) + "imsmanifest.xml", prefix(pkg) + "m1/index.html",
                prefix(pkg) + "m2/index.html");
        assertThat(storage.listKeys("t/" + t.tenantId() + "/scorm/" + pkg + "/MiCurso/")).isEmpty();
        PackageRow r = row(pkg);
        assertThat(r.status()).isEqualTo("READY");
        assertThat(r.version()).isEqualTo(ScormVersion.V2004);
        List<ScoRow> scos = asTenant(() -> packages.scos(pkg));
        assertThat(scos).extracting(ScoRow::href).containsExactly("m1/index.html", "m2/index.html");
        assertThat(scos).extracting(ScoRow::position).containsExactly(0, 1);
    }

    @Test
    void scosAreStoredAsATreeInPreorder() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("varios-12-anidado"), true);
        process(pkg);

        List<ScoRow> scos = asTenant(() -> packages.scos(pkg));
        assertThat(scos).extracting(ScoRow::position).isSorted();
        for (ScoRow s : scos) {
            if (s.parentId() != null) {
                assertThat(scos.stream().filter(p -> p.id().equals(s.parentId())).findFirst()).get()
                        .satisfies(p -> assertThat(p.position()).isLessThan(s.position()));
            }
        }
        assertThat(scos).anyMatch(s -> s.kind() == ScoKind.FOLDER && s.href() == null);
    }

    @Test
    void failureDeletesPartialFilesAndKeepsTheReason() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.crafted(List.of(
                ScormTestZips.Crafted.file("imsmanifest.xml", read(ScormTestZips.folder("una-12").resolve("imsmanifest.xml"))),
                ScormTestZips.Crafted.file("index.html", "<html></html>"),
                ScormTestZips.Crafted.file("../fuera.html", "x"))), true);
        storage.put(prefix(pkg) + "resto-de-un-intento-anterior.html", "text/html", new byte[]{1});   // una réplica que murió a mitad
        process(pkg);

        PackageRow r = row(pkg);
        assertThat(r.status()).isEqualTo("FAILED");
        assertThat(r.failureReason()).isEqualTo("unsafe-path");
        assertThat(r.unzippedBytes()).isZero();
        assertThat(filesOf(pkg)).isEmpty();
        assertThat(asTenant(() -> packages.scos(pkg))).isEmpty();
    }

    /** Un {@code .zip} cuyo directorio central declara menos bytes de los que salen al descomprimir: se corta y no queda nada. */
    @Test
    void anEntryLargerThanDeclaredIsTooLargeAndLeavesNothing() throws IOException {
        UUID pkg = newPackage(scormItem(), lyingZip(), true);
        process(pkg);

        PackageRow r = row(pkg);
        assertThat(r.status()).isEqualTo("FAILED");
        assertThat(r.failureReason()).isEqualTo("too-large");
        assertThat(filesOf(pkg)).isEmpty();
    }

    @Test
    void quotaIsCheckedBeforeExtracting() {
        Path zip = ScormTestZips.zip("una-12");
        long zipSize = size(zip);
        // el .zip ya cuenta en la cuota: quedan 10 bytes, menos que lo descomprimido declarado
        sql(j -> j.update("INSERT INTO tenant_quota(tenant_id, file_bytes_limit) VALUES (?, ?) ON CONFLICT (tenant_id) DO UPDATE SET file_bytes_limit = EXCLUDED.file_bytes_limit",
                t.tenantId(), zipSize + 10));
        UUID pkg = newPackage(scormItem(), zip, true);
        int putsBefore = storage.streamPuts();
        process(pkg);

        PackageRow r = row(pkg);
        assertThat(r.status()).isEqualTo("FAILED");
        assertThat(r.failureReason()).isEqualTo("quota");
        assertThat(filesOf(pkg)).isEmpty();
        assertThat(storage.streamPuts()).isEqualTo(putsBefore);
    }

    @Test
    void storageFailureIsStorage() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        storage.failPuts(true);
        process(pkg);
        storage.failPuts(false);

        PackageRow r = row(pkg);
        assertThat(r.status()).isEqualTo("FAILED");
        assertThat(r.failureReason()).isEqualTo("storage");
        assertThat(filesOf(pkg)).isEmpty();
    }

    @Test
    void missingZipLeavesThePackageUnavailable() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        storage.delete(zipKey(row(pkg).assetId()));
        process(pkg);

        PackageRow r = row(pkg);
        assertThat(r.status()).isEqualTo("UNAVAILABLE");
        assertThat(r.failureReason()).isNull();
        assertThat(r.current()).isTrue();
        assertThat(filesOf(pkg)).isEmpty();
    }

    @Test
    void tempFileIsAlwaysDeleted() {
        UUID ok = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        process(ok);
        assertThat(row(ok).status()).isEqualTo("READY");
        assertThat(tempFilesOf(ok)).isEmpty();

        UUID bad = newPackage(scormItem(), ScormTestZips.notAZip(), true);
        process(bad);
        assertThat(row(bad).failureReason()).isEqualTo("not-zip");
        assertThat(tempFilesOf(bad)).isEmpty();

        UUID storageDown = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        storage.failPuts(true);
        process(storageDown);
        assertThat(row(storageDown).failureReason()).isEqualTo("storage");
        assertThat(tempFilesOf(storageDown)).isEmpty();
    }

    @Test
    void replacementBecomesCurrentOnlyWhenReady() {
        UUID item = scormItem();
        UUID first = newPackage(item, ScormTestZips.zip("una-12"), true);
        process(first);

        UUID replacement = newPackage(item, ScormTestZips.zip("dos-2004-3a"), false);
        assertThat(asTenant(() -> packages.current(item))).get().extracting(PackageRow::id).isEqualTo(first);
        assertThat(asTenant(() -> packages.pendingReplacement(item))).get().extracting(PackageRow::id).isEqualTo(replacement);

        process(replacement);

        assertThat(asTenant(() -> packages.current(item))).get().extracting(PackageRow::id).isEqualTo(replacement);
        assertThat(asTenant(() -> packages.pendingReplacement(item))).isEmpty();
        PackageRow old = row(first);
        assertThat(old.current()).isFalse();
        assertThat(old.status()).isEqualTo("READY");
        assertThat(old.supersededAt()).isNotNull();
        assertThat(row(replacement).supersededAt()).isNull();
    }

    @Test
    void aFailedReplacementLeavesTheCurrentPackage() {
        UUID item = scormItem();
        UUID first = newPackage(item, ScormTestZips.zip("una-12"), true);
        process(first);
        UUID replacement = newPackage(item, ScormTestZips.notAZip(), false);
        process(replacement);

        assertThat(asTenant(() -> packages.current(item))).get().extracting(PackageRow::id).isEqualTo(first);
        assertThat(row(first).supersededAt()).isNull();
        assertThat(asTenant(() -> packages.pendingReplacement(item))).get()
                .satisfies(p -> assertThat(p.id()).isEqualTo(replacement)).satisfies(p -> assertThat(p.status()).isEqualTo("FAILED"));
    }

    /** Una subida nueva desplaza a la anterior pendiente: solo hay un reemplazo pendiente a la vez. */
    @Test
    void aNewReplacementSupersedesThePendingOne() {
        UUID item = scormItem();
        UUID first = newPackage(item, ScormTestZips.zip("una-12"), true);
        process(first);
        UUID r1 = newPackage(item, ScormTestZips.zip("una-12"), false);
        UUID r2 = newPackage(item, ScormTestZips.zip("dos-2004-3a"), false);

        assertThat(asTenant(() -> packages.pendingReplacement(item))).get().extracting(PackageRow::id).isEqualTo(r2);
        assertThat(row(r1).supersededAt()).isNotNull();
        asTenant(() -> jobs.processPending(Instant.now()));
        assertThat(asTenant(() -> packages.current(item))).get().extracting(PackageRow::id).isEqualTo(r2);
        assertThat(row(r1).current()).isFalse();
    }

    /** R5: subir como vigente con el vigente en UNAVAILABLE, PROCESSING o FAILED (con o sin intentos) lo desplaza en la misma transacción. */
    @Test
    void uploadingOverANotReadyCurrentPackageReplacesItAtOnce() {
        for (String status : List.of("UNAVAILABLE", "PROCESSING", "FAILED")) {
            for (boolean withAttempts : List.of(false, true)) {
                UUID item = scormItem();
                UUID old = newPackage(item, ScormTestZips.zip("una-12"), true);
                sql(j -> j.update("UPDATE scorm_package SET status = ?, failure_reason = ? WHERE id = ?", status,
                        "FAILED".equals(status) ? "not-zip" : null, old));
                if (withAttempts) attempt(item, old, false);

                UUID fresh = newPackage(item, ScormTestZips.zip("una-12"), true);

                String label = status + (withAttempts ? " con intentos" : " sin intentos");
                assertThat(asTenant(() -> packages.current(item))).as(label).get().extracting(PackageRow::id).isEqualTo(fresh);
                PackageRow previous = row(old);
                assertThat(previous.current()).as(label).isFalse();
                assertThat(previous.supersededAt()).as(label).isNotNull();
                assertThat(previous.status()).as(label).isEqualTo(status);
            }
        }
    }

    @Test
    void uploadingAsCurrentOverAReadyCurrentPackageIsRefused() {
        UUID item = scormItem();
        UUID first = newPackage(item, ScormTestZips.zip("una-12"), true);
        process(first);
        UUID asset = zipAsset(ScormTestZips.zip("una-12"));
        assertThatThrownBy(() -> asTenant(() -> packages.insertProcessing(item, asset, true, t.adminUserId())))
                .isInstanceOf(IllegalStateException.class);
        assertThat(asTenant(() -> packages.current(item))).get().extracting(PackageRow::id).isEqualTo(first);
    }

    @Test
    void twoClaimsNeverTakeTheSamePackage() {
        UUID a = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        UUID b = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Duration lease = Duration.ofMinutes(30);

        Optional<UUID> first = asTenant(() -> packages.claimNext(now, lease)).map(Claim::packageId);
        Optional<UUID> second = asTenant(() -> packages.claimNext(now, lease)).map(Claim::packageId);
        assertThat(first).isPresent();
        assertThat(second).isPresent();
        assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(a, b);
        assertThat(asTenant(() -> packages.claimNext(now.plusSeconds(60), lease))).isEmpty();
        // la concesión vence a los 30 min (una réplica que murió a mitad): se puede reclamar otra vez
        assertThat(asTenant(() -> packages.claimNext(now.plus(lease).plusSeconds(1), lease))).isPresent();
    }

    /** Mientras una réplica escribe un paquete grande renueva su concesión: otra no lo reclama aunque pasen 30 min desde el reclamo. */
    @Test
    void aRenewedClaimIsNotTakenByAnotherReplica() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Duration lease = Duration.ofMinutes(30);
        Claim claim = asTenant(() -> packages.claimNext(now, lease)).orElseThrow();
        assertThat(claim.packageId()).isEqualTo(pkg);

        assertThat(asTenant(() -> packages.renewClaim(claim, now.plus(Duration.ofMinutes(29))))).isTrue();

        assertThat(asTenant(() -> packages.claimNext(now.plus(Duration.ofMinutes(31)), lease))).isEmpty();
        assertThat(asTenant(() -> packages.claimNext(now.plus(Duration.ofMinutes(60)), lease))).map(Claim::packageId).contains(pkg);
    }

    @Test
    void concurrentClaimsNeverTakeTheSamePackage() throws Exception {
        List<UUID> created = new ArrayList<>();
        for (int i = 0; i < 6; i++) created.add(newPackage(scormItem(), ScormTestZips.zip("una-12"), true));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<UUID> claimed = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            threads.add(Thread.ofPlatform().start(() -> {
                Optional<Claim> next;
                while ((next = asTenant(() -> packages.claimNext(now, Duration.ofMinutes(30)))).isPresent()) claimed.add(next.get().packageId());
            }));
        }
        for (Thread th : threads) th.join();
        assertThat(claimed).containsExactlyInAnyOrderElementsOf(created);
    }

    /**
     * Un reclamo hecho tarde en una pasada larga usa la hora real, no la del comienzo de la pasada: otra réplica no lo puede reclamar
     * enseguida (con la hora de la pasada nacería ya vencido).
     */
    @Test
    void aClaimMadeLateInAPassIsNotReclaimableByAnotherWorker() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        Instant passStart = Instant.now().minus(Duration.ofMinutes(40));

        Claim late = asTenant(() -> jobs.nextClaim(passStart)).orElseThrow();
        assertThat(late.packageId()).isEqualTo(pkg);

        assertThat(asTenant(() -> packages.claimNext(Instant.now(), ScormJobs.LEASE))).isEmpty();
    }

    /** Ficha del reclamo: un dueño desplazado (su concesión venció y otra réplica lo reclamó) ya no puede renovar ni marcar el paquete. */
    @Test
    void aStaleHolderCanNoLongerMarkOrRenew() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        Instant now = Instant.now();
        Claim stale = asTenant(() -> packages.claimNext(now.minus(Duration.ofMinutes(31)), ScormJobs.LEASE)).orElseThrow();
        Claim owner = asTenant(() -> packages.claimNext(now, ScormJobs.LEASE)).orElseThrow();
        assertThat(owner.packageId()).isEqualTo(pkg);
        assertThat(owner.token()).isNotEqualTo(stale.token());
        Manifest manifest = new Manifest(ScormVersion.V12, "T", List.of(
                new ManifestNode("I1", null, 0, "M", ScoKind.SCO, "index.html", null, null, null, null, null)));

        assertThat(asTenant(() -> packages.renewClaim(stale, now))).isFalse();
        assertThat(asTenant(() -> packages.markExtracting(stale, 10))).isFalse();
        assertThat(asTenant(() -> packages.markReady(stale, manifest, 10, 1, now))).isFalse();
        assertThat(asTenant(() -> packages.markFailed(stale, PackageFailure.Reason.STORAGE))).isFalse();
        assertThat(asTenant(() -> packages.markUnavailable(stale))).isFalse();
        PackageRow r = row(pkg);
        assertThat(r.status()).isEqualTo("PROCESSING");
        assertThat(r.unzippedBytes()).isZero();
        assertThat(asTenant(() -> packages.scos(pkg))).isEmpty();

        assertThat(asTenant(() -> packages.renewClaim(owner, now))).isTrue();
        assertThat(asTenant(() -> packages.markReady(owner, manifest, 10, 1, now))).isTrue();
        assertThat(row(pkg).status()).isEqualTo("READY");
    }

    /** Un {@link Error} al procesar (no de la máquina virtual) marca el paquete {@code storage}, borra lo escrito y la pasada sigue. */
    @Test
    void anErrorMarksThePackageAsStorageAndThePassGoesOn() {
        UUID poisoned = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        storage.failPutsWith(new LinkageError("simulado"));
        assertThat(asTenant(() -> jobs.processPending(Instant.now()))).isEqualTo(1);
        storage.failPutsWith(null);

        PackageRow r = row(poisoned);
        assertThat(r.status()).isEqualTo("FAILED");
        assertThat(r.failureReason()).isEqualTo("storage");
        assertThat(filesOf(poisoned)).isEmpty();
        assertThat(tempFilesOf(poisoned)).isEmpty();
        UUID next = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        assertThat(asTenant(() -> jobs.processPending(Instant.now()))).isEqualTo(1);
        assertThat(row(next).status()).isEqualTo("READY");
    }

    /** Un error de la máquina virtual también marca el paquete (no queda venenoso) y después se vuelve a lanzar. */
    @Test
    void aVirtualMachineErrorMarksThePackageAndIsRethrown() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        storage.failPutsWith(new StackOverflowError("simulado"));
        assertThatThrownBy(() -> process(pkg)).isInstanceOf(StackOverflowError.class);
        storage.failPutsWith(null);

        assertThat(row(pkg).failureReason()).isEqualTo("storage");
        assertThat(tempFilesOf(pkg)).isEmpty();
    }

    /** Una réplica que muere a mitad (sin poder marcar nada) tres veces: el paquete se da por venenoso y se borra lo que escribió. */
    @Test
    void aPackageClaimedThreeTimesWithoutFinishingFailsAsStorage() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        sql(j -> j.update("UPDATE scorm_package SET claim_count = 3, claimed_at = now() - interval '1 hour', claim_token = gen_random_uuid() WHERE id = ?", pkg));
        storage.put(prefix(pkg) + "a-medias.html", "text/html", new byte[]{1});

        assertThat(asTenant(() -> jobs.processPending(Instant.now()))).isZero();

        PackageRow r = row(pkg);
        assertThat(r.status()).isEqualTo("FAILED");
        assertThat(r.failureReason()).isEqualTo("storage");
        assertThat(filesOf(pkg)).isEmpty();
        // con la concesión aún vigente no se toca (una réplica viva lo está procesando)
        UUID alive = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        sql(j -> j.update("UPDATE scorm_package SET claim_count = 3, claimed_at = now(), claim_token = gen_random_uuid() WHERE id = ?", alive));
        asTenant(() -> jobs.processPending(Instant.now()));
        assertThat(row(alive).status()).isEqualTo("PROCESSING");
    }

    @Test
    void aPackageWithoutZipIsUnavailableAndItsLeftoversAreDeleted() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        sql(j -> j.update("UPDATE scorm_package SET asset_id = NULL WHERE id = ?", pkg));
        storage.put(prefix(pkg) + "resto.html", "text/html", new byte[]{1});

        process(pkg);

        assertThat(row(pkg).status()).isEqualTo("UNAVAILABLE");
        assertThat(filesOf(pkg)).isEmpty();
    }

    /**
     * El ítem se borra mientras se descarga el {@code .zip}: el reclamo se pierde (la fila ya no está) y los restos bajo su prefijo se borran,
     * porque nadie más los reclamará nunca.
     */
    @Test
    void aClaimLostBecauseThePackageWasDeletedDeletesItsLeftovers() {
        UUID item = scormItem();
        UUID pkg = newPackage(item, ScormTestZips.zip("una-12"), true);
        storage.put(prefix(pkg) + "resto.html", "text/html", new byte[]{1});
        storage.onNextRead(() -> sql(j -> j.update("DELETE FROM course_item WHERE id = ?", item)));

        process(pkg);

        assertThat(asTenant(() -> packages.find(pkg))).isEmpty();
        assertThat(filesOf(pkg)).isEmpty();
    }

    /** Una réplica que pierde el reclamo pero cuyo paquete sigue existiendo no toca sus archivos: son de quien lo tiene ahora. */
    @Test
    void aClaimLostToAnotherReplicaKeepsItsFiles() {
        UUID pkg = newPackage(scormItem(), ScormTestZips.zip("una-12"), true);
        storage.put(prefix(pkg) + "de-otra.html", "text/html", new byte[]{1});
        storage.onNextRead(() -> sql(j -> j.update("UPDATE scorm_package SET claim_token = gen_random_uuid() WHERE id = ?", pkg)));

        process(pkg);

        assertThat(row(pkg).status()).isEqualTo("PROCESSING");
        assertThat(filesOf(pkg)).containsExactly(prefix(pkg) + "de-otra.html");
    }

    /** Los temporales que dejó una réplica que murió a mitad se borran pasada la concesión; los recientes y los ajenos no. */
    @Test
    void staleTempFilesAreDeleted() throws IOException {
        Files.createDirectories(props.workDir());
        Path old = Files.createTempFile(props.workDir(), PackageProcessor.TEMP_PREFIX + UUID.randomUUID() + "-", ".zip");
        Path recent = Files.createTempFile(props.workDir(), PackageProcessor.TEMP_PREFIX + UUID.randomUUID() + "-", ".zip");
        Path foreign = Files.createTempFile(props.workDir(), "otra-app-", ".zip");
        Instant twoHoursAgo = Instant.now().minus(Duration.ofHours(2));
        Files.setLastModifiedTime(old, java.nio.file.attribute.FileTime.from(twoHoursAgo));
        Files.setLastModifiedTime(foreign, java.nio.file.attribute.FileTime.from(twoHoursAgo));
        try {
            assertThat(processor.deleteStaleTempFiles(Instant.now())).isGreaterThanOrEqualTo(1);
            assertThat(old).doesNotExist();
            assertThat(recent).exists();
            assertThat(foreign).exists();
        } finally {
            Files.deleteIfExists(old);
            Files.deleteIfExists(recent);
            Files.deleteIfExists(foreign);
        }
    }

    @Test
    void scormPrefixGuardRefusesAnythingButAPackagePrefix() {
        assertThatThrownBy(() -> PackageFiles.requirePackagePrefix("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PackageFiles.requirePackagePrefix("t/" + t.tenantId() + "/")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PackageFiles.requirePackagePrefix("t/" + t.tenantId() + "/scorm/" + UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PackageFiles.requirePackagePrefix("t/" + t.tenantId() + "/prv/" + UUID.randomUUID() + "/"))
                .isInstanceOf(IllegalArgumentException.class);
        String ok = PackageFiles.prefix(t.tenantId(), UUID.randomUUID());
        assertThat(PackageFiles.requirePackagePrefix(ok)).isEqualTo(ok);
    }

    // ------------------------------------------------------------------ auxiliares

    private List<Path> tempFilesOf(UUID pkg) {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> dir = Files.newDirectoryStream(props.workDir(), PackageProcessor.TEMP_PREFIX + pkg + "*")) {
            dir.forEach(out::add);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    private static long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] read(Path p) {
        try {
            return Files.readAllBytes(p);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** El paquete {@code una-12} con un {@code index.html} de 5000 bytes que el directorio central declara de 100. */
    private static Path lyingZip() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry("imsmanifest.xml"));
            out.write(read(ScormTestZips.folder("una-12").resolve("imsmanifest.xml")));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("index.html"));
            out.write("a".repeat(5000).getBytes(StandardCharsets.US_ASCII));
            out.closeEntry();
        }
        byte[] zip = bytes.toByteArray();
        ByteBuffer buf = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN);
        boolean patched = false;
        for (int i = 0; i + 46 < zip.length; i++) {
            if (buf.getInt(i) != 0x02014b50) continue;
            int nameLength = Short.toUnsignedInt(buf.getShort(i + 28));
            String name = new String(zip, i + 46, nameLength, StandardCharsets.UTF_8);
            if (name.equals("index.html")) {
                buf.putInt(i + 24, 100);   // tamaño descomprimido declarado
                patched = true;
            }
        }
        assertThat(patched).isTrue();
        Path file = Files.createTempFile("scorm-lying-", ".zip");
        file.toFile().deleteOnExit();
        Files.write(file, zip);
        return file;
    }
}
