package cloud.aulasvirtuales.lms.gradebook.internal.calc;

import static cloud.aulasvirtuales.lms.gradebook.internal.calc.Node.Method.PERCENT;
import static cloud.aulasvirtuales.lms.gradebook.internal.calc.Node.Method.SUM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.gradebook.internal.calc.Result.NodeResult;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class GradeCalculatorTest {
    private static BigDecimal n(String v) { return new BigDecimal(v); }

    private static Node graded(String id, String points, String max) { return Node.item(id, null, CellValue.graded(n(points), n(max))); }
    private static Node graded(String id, String weight, String points, String max) { return Node.item(id, n(weight), CellValue.graded(n(points), n(max))); }
    private static Node pending(String id, String max) { return Node.item(id, null, CellValue.pending(n(max))); }
    private static Node pending(String id, String weight, String max) { return Node.item(id, n(weight), CellValue.pending(n(max))); }
    private static Node missed(String id, String max) { return Node.item(id, null, CellValue.missed(n(max))); }
    private static Node exempt(String id, String max) { return Node.item(id, null, CellValue.exempt(n(max))); }
    private static Node sum(String id, Node... children) { return Node.category(id, SUM, null, children); }
    private static Node sum(String id, String weight, Node... children) { return Node.category(id, SUM, n(weight), children); }
    private static Node percent(String id, Node... children) { return Node.category(id, PERCENT, null, children); }
    private static Node percent(String id, String weight, Node... children) { return Node.category(id, PERCENT, n(weight), children); }

    @Test
    void sumWithPendingCountsOnlyGradedAndIsNotDefinitive() {
        NodeResult root = GradeCalculator.compute(sum("root", graded("a", "8", "10"), pending("b", "20"), graded("c", "30", "50"))).root();

        assertThat(root.ratio()).isCloseTo(n("0.6333333333333333333333333333333333"), org.assertj.core.api.Assertions.within(n("1E-30")));
        assertThat(root.ratio().multiply(n("60"))).isCloseTo(n("38"), org.assertj.core.api.Assertions.within(n("1E-20")));
        assertThat(root.definitive()).isFalse();
        assertThat(root.pending()).isEqualTo(1);
    }

    @Test
    void missedCountsAsZeroOverItsMaximum() {
        NodeResult root = GradeCalculator.compute(sum("root", graded("a", "8", "10"), missed("b", "10"))).root();

        assertThat(root.ratio()).isEqualByComparingTo("0.4");
        assertThat(root.definitive()).isTrue();
        assertThat(root.pending()).isZero();
    }

    @Test
    void exemptLeavesNumeratorAndDenominator() {
        NodeResult root = GradeCalculator.compute(sum("root", graded("a", "5", "10"), exempt("b", "90"))).root();

        assertThat(root.ratio()).isEqualByComparingTo("0.5");
        assertThat(root.definitive()).isTrue();
    }

    @Test
    void sumEffectiveWeightIsTheShareOfCountedMaximums() {
        Result r = GradeCalculator.compute(sum("root", graded("a", "8", "10"), pending("b", "20"), graded("c", "30", "30"), exempt("d", "5")));

        assertThat(r.of("a").effectiveWeight()).isEqualByComparingTo("25");
        assertThat(r.of("c").effectiveWeight()).isEqualByComparingTo("75");
        assertThat(r.of("b").effectiveWeight()).isEqualByComparingTo("0");
        assertThat(r.of("d").effectiveWeight()).isEqualByComparingTo("0");
        assertThat(r.root().effectiveWeight()).isEqualByComparingTo("100");
    }

    @Test
    void percentRedistributesTheWeightOfAnEmptyChildForTheUpToDateGrade() {
        Node root = percent("root", graded("a", "40", "8", "10"), pending("b", "60", "10"));
        Result r = GradeCalculator.compute(root);

        assertThat(r.root().ratio()).isEqualByComparingTo("0.8");
        assertThat(r.of("a").effectiveWeight()).isEqualByComparingTo("100");
        assertThat(r.of("b").effectiveWeight()).isEqualByComparingTo("0");
        assertThat(r.root().definitive()).isFalse();
        assertThat(r.root().pending()).isEqualTo(1);
    }

    @Test
    void percentIsTheWeightedMeanWhenEverythingCounts() {
        Result r = GradeCalculator.compute(percent("root", graded("a", "40", "5", "10"), graded("b", "60", "9", "10")));

        assertThat(r.root().ratio()).isEqualByComparingTo("0.74");
        assertThat(r.root().definitive()).isTrue();
        assertThat(r.of("a").effectiveWeight()).isEqualByComparingTo("40");
        assertThat(r.of("b").effectiveWeight()).isEqualByComparingTo("60");
    }

    @Test
    void definitiveOnceNothingIsPending() {
        Node open = percent("root", graded("a", "50", "10", "10"), pending("b", "50", "10"));
        Node closed = percent("root", graded("a", "50", "10", "10"), Node.item("b", n("50"), CellValue.missed(n("10"))));

        assertThat(GradeCalculator.compute(open).root().definitive()).isFalse();
        assertThat(GradeCalculator.compute(closed).root().definitive()).isTrue();
        assertThat(GradeCalculator.compute(closed).root().ratio()).isEqualByComparingTo("0.5");
    }

    @Test
    void twoLevelTreeWithSumInsidePercentBlocks() {
        Node tareas = sum("tareas", "40", graded("t1", "8", "10"), graded("t2", "15", "20"), pending("t3", "10"));
        Node examenes = sum("examenes", "60", graded("e1", "45", "50"));
        Node bloque = percent("b1", "100", tareas, examenes);
        Result r = GradeCalculator.compute(percent("root", bloque));

        // tareas = 23/30; examenes = 0.9; bloque = 0.4*23/30 + 0.6*0.9 = 0.30666.. + 0.54
        assertThat(r.of("tareas").ratio()).isCloseTo(n("0.7666666666666666666666666666666667"), org.assertj.core.api.Assertions.within(n("1E-30")));
        assertThat(r.of("examenes").ratio()).isEqualByComparingTo("0.9");
        assertThat(r.of("b1").ratio().doubleValue()).isCloseTo(0.8466666666666667, org.assertj.core.data.Offset.offset(1e-12));
        assertThat(r.root().ratio()).isEqualByComparingTo(r.of("b1").ratio());
        assertThat(r.of("tareas").pending()).isEqualTo(1);
        assertThat(r.root().pending()).isEqualTo(1);
        assertThat(r.root().definitive()).isFalse();
        assertThat(r.of("examenes").definitive()).isTrue();
    }

    @Test
    void aCategoryWithNothingCountingIsLeftOutAndRedistributesInTheParent() {
        Node vacia = sum("vacia", "50", pending("p", "10"));
        Node llena = sum("llena", "50", graded("g", "6", "10"));
        Result r = GradeCalculator.compute(percent("root", vacia, llena));

        assertThat(r.of("vacia").ratio()).isNull();
        assertThat(r.of("vacia").effectiveWeight()).isEqualByComparingTo("0");
        assertThat(r.of("llena").effectiveWeight()).isEqualByComparingTo("100");
        assertThat(r.root().ratio()).isEqualByComparingTo("0.6");
    }

    @Test
    void everythingExemptGivesNoGradeAndIsDefinitive() {
        NodeResult root = GradeCalculator.compute(sum("root", exempt("a", "10"), exempt("b", "20"))).root();

        assertThat(root.ratio()).isNull();
        assertThat(root.definitive()).isTrue();
        assertThat(root.effectiveWeight()).isEqualByComparingTo("0");
    }

    @Test
    void everythingPendingGivesNoGradeAndIsNotDefinitive() {
        NodeResult root = GradeCalculator.compute(percent("root", pending("a", "50", "10"), pending("b", "50", "10"))).root();

        assertThat(root.ratio()).isNull();
        assertThat(root.definitive()).isFalse();
        assertThat(root.pending()).isEqualTo(2);
    }

    @Test
    void emptyCategoryHasNoGrade() {
        NodeResult root = GradeCalculator.compute(sum("root")).root();

        assertThat(root.ratio()).isNull();
        assertThat(root.definitive()).isTrue();
    }

    @Test
    void zeroWeightDoesNotCountNorBlockDefinitive() {
        Node root = percent("root", graded("a", "100", "7", "10"), graded("b", "0", "10", "10"), pending("c", "0", "10"));
        Result r = GradeCalculator.compute(root);

        assertThat(r.root().ratio()).isEqualByComparingTo("0.7");
        assertThat(r.of("b").effectiveWeight()).isEqualByComparingTo("0");
        assertThat(r.of("c").effectiveWeight()).isEqualByComparingTo("0");
        assertThat(r.root().definitive()).isTrue();
        assertThat(r.root().pending()).isZero();
        assertThat(r.of("c").pending()).isEqualTo(1);
    }

    @Test
    void onlyZeroWeightChildrenGiveNoGrade() {
        NodeResult root = GradeCalculator.compute(percent("root", graded("a", "0", "10", "10"))).root();

        assertThat(root.ratio()).isNull();
    }

    @Test
    void keepsFullPrecisionWithoutIntermediateRounding() {
        NodeResult root = GradeCalculator.compute(percent("root", graded("a", "33.33", "1", "3"), graded("b", "66.67", "2", "3"))).root();

        // 0.3333..*33.33 + 0.6666..*66.67 = 55.55666... /100: no se redondea a 2 decimales
        assertThat(root.ratio().scale()).isGreaterThan(10);
        assertThat(root.ratio().doubleValue()).isCloseTo(0.5555666666666667, org.assertj.core.data.Offset.offset(1e-12));
    }

    @Test
    void pointsAboveTheMaximumAreNotClamped() {
        assertThat(GradeCalculator.compute(sum("root", graded("a", "12", "10"))).root().ratio()).isEqualByComparingTo("1.2");
    }

    @Test
    void structuralErrorsAreRejected() {
        assertThatThrownBy(() -> GradeCalculator.compute(sum("root", sum("inner", graded("a", "1", "2")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GradeCalculator.compute(percent("root", graded("a", "1", "2"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GradeCalculator.compute(sum("root", graded("a", "1", "2"), graded("a", "1", "2"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CellValue.graded(n("1"), n("0"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CellValue(CellValue.State.GRADED, null, n("10"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void negativePointsAreRejected() {
        assertThatThrownBy(() -> CellValue.graded(n("-0.01"), n("10"))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("points");
        assertThat(CellValue.graded(n("0"), n("10")).points()).isEqualByComparingTo("0");
    }

    @Test
    void aPercentageUnderASumIsRejectedInsteadOfIgnored() {
        assertThatThrownBy(() -> GradeCalculator.compute(sum("root", graded("a", "1", "2"), graded("b", "50", "1", "2"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("b");
    }

    @Test
    void anItemIsNotARoot() {
        assertThatThrownBy(() -> GradeCalculator.compute(graded("a", "1", "2"))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("root");
    }
}
