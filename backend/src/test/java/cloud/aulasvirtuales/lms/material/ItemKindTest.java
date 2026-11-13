package cloud.aulasvirtuales.lms.material;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ItemKindTest {

    @Test
    void quizIsAGradableActivityInTheAssessmentBlock() {
        assertThat(ItemKind.QUIZ.isActivity()).isTrue();
        assertThat(ItemKind.QUIZ.isGradable()).isTrue();
        assertThat(ItemBlock.defaultFor(ItemKind.QUIZ)).isEqualTo(ItemBlock.ASSESSMENT);
    }

    @Test
    void otherKindsKeepTheirBlockAndGradability() {
        assertThat(ItemBlock.defaultFor(ItemKind.ASSIGNMENT)).isEqualTo(ItemBlock.ACTIVITIES);
        assertThat(ItemBlock.defaultFor(ItemKind.FORUM)).isEqualTo(ItemBlock.ACTIVITIES);
        assertThat(ItemBlock.defaultFor(ItemKind.FILE)).isEqualTo(ItemBlock.RESOURCES);
        assertThat(ItemKind.ASSIGNMENT.isGradable()).isTrue();
        assertThat(ItemKind.FORUM.isGradable()).isFalse();
    }
}
