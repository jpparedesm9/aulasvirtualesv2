package cloud.aulasvirtuales.lms.quiz.internal.grading;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class QuestionDataJsonTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();

    @Test
    void questionDataRoundTripsWithTheTypeDiscriminator() throws Exception {
        QuestionData data = new QuestionData.Choice(List.of(new QuestionData.Choice.Option("a", "A", new BigDecimal("0.3333333"), "ok")), true);
        String json = mapper.writeValueAsString(data);
        assertThat(json).contains("\"type\":\"choice\"");
        assertThat(mapper.readValue(json, QuestionData.class)).isEqualTo(data);
    }

    @Test
    void everyQuestionDataVariantRoundTrips() throws Exception {
        List<QuestionData> all = List.of(
                new QuestionData.TrueFalse(true, "si", "no"),
                new QuestionData.ShortAnswer(List.of(new QuestionData.ShortAnswer.Accepted("x*", BigDecimal.ONE, null)), true, true),
                new QuestionData.Numerical(List.of(new QuestionData.Numerical.NumAnswer(new BigDecimal("3.14"), new BigDecimal("0.01"), BigDecimal.ONE, null))),
                new QuestionData.Matching(List.of(new QuestionData.Matching.Pair("p", "q", "r")), List.of("d")),
                new QuestionData.Ordering(List.of(new QuestionData.Ordering.OrderItem("i", "t"))),
                new QuestionData.Essay(1, 2, "guía"),
                new QuestionData.Description());
        for (QuestionData data : all) {
            assertThat(mapper.readValue(mapper.writeValueAsString(data), QuestionData.class)).isEqualTo(data);
        }
    }

    @Test
    void responsesRoundTripWithTheTypeDiscriminator() throws Exception {
        List<Response> all = List.of(
                new Response.Chosen(Set.of("a")),
                new Response.Bool(true),
                new Response.Text("hola"),
                new Response.Matched(Map.of("p1", "r1")),
                new Response.Ordered(List.of("a", "b")));
        for (Response response : all) {
            String json = mapper.writeValueAsString(response);
            assertThat(json).contains("\"type\":");
            assertThat(mapper.readValue(json, Response.class)).isEqualTo(response);
        }
    }

    @Test
    void trueFalseWithoutCorrectDeserializesAsNull() throws Exception {
        QuestionData data = mapper.readValue("{\"type\":\"trueFalse\"}", QuestionData.class);
        assertThat(((QuestionData.TrueFalse) data).correct()).isNull();
    }
}
