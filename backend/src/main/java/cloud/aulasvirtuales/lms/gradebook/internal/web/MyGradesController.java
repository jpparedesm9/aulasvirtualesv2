package cloud.aulasvirtuales.lms.gradebook.internal.web;

import cloud.aulasvirtuales.lms.gradebook.internal.GradebookReader;
import cloud.aulasvirtuales.lms.gradebook.internal.GradebookReader.MyCourseGrade;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** «Mis notas»: los cursos en los que la persona es estudiante, con su nota oficial. */
@RestController
@RequestMapping("/api/tenant/me/grades")
@PreAuthorize("hasRole('USER')")
public class MyGradesController {

    private final GradebookReader reader;

    public MyGradesController(GradebookReader reader) { this.reader = reader; }

    @GetMapping
    public ResponseEntity<List<MyCourseGrade>> list() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reader.myCourses());
    }
}
