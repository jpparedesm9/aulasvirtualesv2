package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.pagoplux.PayerData;
import java.lang.annotation.Annotation;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * El cuerpo del pedido de pago ({@link PagoPluxDtos.PayerBody}) y los datos que validan los perfiles de facturación ({@link PayerData})
 * llevan las mismas restricciones campo a campo: un perfil guardado no puede fallar luego al pagar por su forma.
 */
class PayerConstraintsParityTest {

    @Test
    void payerBodyAndPayerDataCarryTheSameConstraints() {
        Map<String, Set<String>> body = constraints(PagoPluxDtos.PayerBody.class);
        Map<String, Set<String>> data = constraints(PayerData.class);

        assertThat(body.keySet()).containsExactlyInAnyOrder("identification", "name", "phone", "address", "email");
        assertThat(data).isEqualTo(body);
        assertThat(body.get("email")).anyMatch(a -> a.contains("Email"));
        assertThat(body.values()).allMatch(set -> set.stream().anyMatch(a -> a.contains("Size")) && set.stream().anyMatch(a -> a.contains("NotBlank")));
    }

    /** Por componente, las anotaciones de validación del campo con todos sus atributos ({@code max}, {@code message}…). */
    private static Map<String, Set<String>> constraints(Class<? extends Record> type) {
        Map<String, Set<String>> out = new TreeMap<>();
        for (RecordComponent c : type.getRecordComponents()) {
            try {
                Annotation[] annotations = type.getDeclaredField(c.getName()).getAnnotations();
                out.put(c.getName(), Arrays.stream(annotations).filter(a -> a.annotationType().getPackageName().startsWith("jakarta.validation"))
                        .map(Annotation::toString).collect(Collectors.toSet()));
            } catch (NoSuchFieldException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }
}
