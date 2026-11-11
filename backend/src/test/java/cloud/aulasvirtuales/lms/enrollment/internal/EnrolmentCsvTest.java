package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EnrolmentCsvTest {

    @Test
    void parsesTheGroupColumnUnderAnyOfItsHeaders() {
        for (String h : new String[]{"paralelo", "group", "grupo", "seccion", "section", "Paralelo"}) {
            var rows = EnrolmentCsv.parse("login," + h + "\nana, A1 \nluis,\n");
            assertThat(rows).hasSize(2);
            assertThat(rows.get(0).group()).isEqualTo("A1");
            assertThat(rows.get(1).group()).isNull();
        }
        assertThat(EnrolmentCsv.parse("paralelo;login;role\nMañana;ana;student").get(0).group()).isEqualTo("Mañana");
    }

    @Test
    void withoutAHeaderTheGroupIsTheFifthColumn() {
        assertThat(EnrolmentCsv.parse("ana,student,,,B2").get(0).group()).isEqualTo("B2");
        assertThat(EnrolmentCsv.parse("ana,student,2026-01-01,2027-01-01").get(0).group()).isNull();
    }

    @Test
    void aFileWithoutTheColumnParsesAsBefore() {
        var row = EnrolmentCsv.parse("login,role,start,end\nana,teacher,2026-03-01,\n").get(0);
        assertThat(row.login()).isEqualTo("ana");
        assertThat(row.role()).isEqualTo("teacher");
        assertThat(row.start()).isNotNull();
        assertThat(row.group()).isNull();
        assertThat(row.parseError()).isNull();
    }
}
