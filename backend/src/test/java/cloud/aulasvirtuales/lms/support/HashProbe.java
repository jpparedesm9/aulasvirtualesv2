package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Durante un rato, todos los beans de la aplicación calculan sus hashes con este {@link PasswordHasher}: hace el cálculo de verdad y
 * además apunta si en ese momento el hilo tenía una transacción abierta, es decir, una conexión del pool tomada. Sirve para comprobar
 * de punta a punta (por HTTP, con los beans reales) que el hash, caro a propósito, se calcula sin retener una conexión.
 *
 * <p>Cambia el campo en los beans en vez de sustituir el bean, porque un contexto de Spring propio agota las conexiones de la suite.
 * Úsese con {@code try (HashProbe probe = HashProbe.install(context))}: al cerrar, cada bean recupera su hasher.
 */
public final class HashProbe extends PasswordHasher implements AutoCloseable {

    private static final String APP_PACKAGE = "cloud.aulasvirtuales.";

    private final List<Boolean> withConnection = new CopyOnWriteArrayList<>();
    private final List<Runnable> undo = new ArrayList<>();

    private HashProbe() { }

    public static HashProbe install(ApplicationContext context) {
        HashProbe probe = new HashProbe();
        try {
            for (String name : context.getBeanNamesForType(Object.class, false, false)) {
                Object bean = AopTestUtils.getUltimateTargetObject(context.getBean(name));
                for (Class<?> c = bean.getClass(); c != null && c.getName().startsWith(APP_PACKAGE); c = c.getSuperclass()) {
                    for (Field field : c.getDeclaredFields()) {
                        if (field.getType() == PasswordHasher.class && !Modifier.isStatic(field.getModifiers())) probe.replace(bean, field);
                    }
                }
            }
            if (probe.undo.isEmpty()) throw new IllegalStateException("ningún bean guarda un PasswordHasher");
            return probe;
        } catch (RuntimeException e) {
            probe.close();   // si falla a medias, nada queda cambiado: el try-with-resources de quien llama no llegó a empezar
            throw e;
        }
    }

    private void replace(Object bean, Field field) {
        try {
            field.setAccessible(true);
            Object original = field.get(bean);
            field.set(bean, this);
            undo.add(() -> {
                try {
                    field.set(bean, original);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            });
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Por cada cálculo (hash o verificación), en orden: {@code true} si el hilo tenía una transacción abierta. */
    public List<Boolean> withConnection() { return List.copyOf(withConnection); }

    @Override
    public String hash(String raw) {
        withConnection.add(holdsConnection());
        return super.hash(raw);
    }

    @Override
    public boolean matches(String raw, String hash) {
        withConnection.add(holdsConnection());
        return super.matches(raw, hash);
    }

    /**
     * La conexión atada al hilo delata también la transacción que se abre dentro de un método NOT_SUPPORTED o SUPPORTS: ahí
     * {@code isActualTransactionActive()} dice que no aunque la haya.
     */
    private static boolean holdsConnection() {
        return TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.getResourceMap().values().stream().anyMatch(ConnectionHolder.class::isInstance);
    }

    @Override
    public void close() {
        undo.forEach(Runnable::run);
        undo.clear();
    }
}
