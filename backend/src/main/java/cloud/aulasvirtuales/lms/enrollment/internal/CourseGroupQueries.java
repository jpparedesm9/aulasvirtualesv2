package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.RoleView;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implementación JDBC de {@link CourseGroups}: SQL directo sobre {@code course_group}, {@code course_group_member} y
 * {@code enrollment}; la RLS acota la institución. Aquí vive la regla de visibilidad por paralelo.
 */
@Component
@Transactional(readOnly = true)
class CourseGroupQueries implements CourseGroups {
    private static final String SEPARATE = "SEPARATE";

    private final JdbcClient jdbc;
    private final Courses courses;
    private final Permissions permissions;

    CourseGroupQueries(JdbcTemplate template, Courses courses, Permissions permissions) {
        this.jdbc = JdbcClient.create(template);
        this.courses = courses;
        this.permissions = permissions;
    }

    @Override
    public List<GroupRef> of(UUID courseId) {
        return jdbc.sql("SELECT id, name FROM course_group WHERE course_id = :course ORDER BY sort_order, lower(name), name, id")
                .param("course", courseId).query(CourseGroupQueries::ref).list();
    }

    @Override
    public List<GroupRef> groupsOf(UUID userId, UUID courseId) {
        return jdbc.sql("""
                SELECT g.id, g.name FROM course_group g JOIN course_group_member m ON m.group_id = g.id
                WHERE g.course_id = :course AND m.user_id = :user
                ORDER BY g.sort_order, lower(g.name), g.name, g.id""")
                .param("course", courseId).param("user", userId).query(CourseGroupQueries::ref).list();
    }

    @Override
    public Map<UUID, List<GroupRef>> groupsByUser(UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return Map.of();
        Map<UUID, List<GroupRef>> out = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT m.user_id, g.id, g.name FROM course_group_member m JOIN course_group g ON g.id = m.group_id
                WHERE m.course_id = :course AND m.user_id IN (:users)
                ORDER BY g.sort_order, lower(g.name), g.name, g.id""")
                .param("course", courseId).param("users", List.copyOf(userIds))
                .query((rs, n) -> out.computeIfAbsent(rs.getObject("user_id", UUID.class), k -> new ArrayList<>()).add(ref(rs, n)))
                .list();
        return out;
    }

    @Override
    public boolean isRestricted(UUID viewerId, UUID courseId) {
        return isRestricted(viewerId, courses.require(courseId));
    }

    @Override
    public List<UUID> visibleStudentIds(UUID viewerId, UUID courseId, UUID group) {
        CourseView c = courses.require(courseId);
        return students(viewerId, c, isRestricted(viewerId, c), group, null);
    }

    @Override
    public boolean canSeeStudent(UUID viewerId, UUID courseId, UUID studentId) {
        CourseView c = courses.require(courseId);
        return !students(viewerId, c, isRestricted(viewerId, c), null, studentId).isEmpty();
    }

    @Override
    public boolean canSeePerson(UUID viewerId, UUID courseId, UUID userId) {
        CourseView c = courses.require(courseId);
        return !visibleAmong(viewerId, c, isRestricted(viewerId, c), List.of(userId)).isEmpty();
    }

    @Override
    public Set<UUID> visiblePeople(UUID viewerId, UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return Set.of();
        CourseView c = courses.require(courseId);
        if (!isRestricted(viewerId, c)) return new LinkedHashSet<>(userIds);
        Set<UUID> out = visibleAmong(viewerId, c, true, userIds);
        List<String> studentRoles = rolesOf("STUDENT");
        JdbcClient.StatementSpec staff = jdbc.sql("SELECT DISTINCT user_id FROM enrollment WHERE course_id = :course AND user_id IN (:users)"
                + (studentRoles.isEmpty() ? "" : " AND role_code NOT IN (:roles)")).param("course", c.id()).param("users", List.copyOf(userIds));
        if (!studentRoles.isEmpty()) staff = staff.param("roles", studentRoles);
        out.addAll(staff.query(UUID.class).list());
        return out;
    }

    @Override
    public Set<UUID> visibleStudents(UUID viewerId, UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return Set.of();
        List<String> studentRoles = rolesOf("STUDENT");
        if (studentRoles.isEmpty()) return Set.of();
        CourseView c = courses.require(courseId);
        boolean restricted = isRestricted(viewerId, c);
        // cualquier estado de matrícula (sin «effective»); con restricción, solo quien comparte paralelo: sin excepción de personal
        JdbcClient.StatementSpec spec = jdbc.sql("""
                SELECT DISTINCT e.user_id FROM enrollment e
                WHERE e.course_id = :course AND e.role_code IN (:roles) AND e.user_id IN (:users)""" + (restricted ? sharesAGroup("e.user_id") : ""))
                .param("course", c.id()).param("roles", studentRoles).param("users", List.copyOf(userIds));
        if (restricted) spec = spec.param("viewer", viewerId);
        Set<UUID> found = new java.util.HashSet<>(spec.query(UUID.class).list());
        Set<UUID> out = new LinkedHashSet<>();
        for (UUID u : userIds) if (found.contains(u)) out.add(u);   // en el orden pedido
        return out;
    }

    @Override
    public boolean seesGroup(UUID viewerId, UUID courseId, UUID groupId) {
        CourseView c = courses.require(courseId);
        return seesGroup(viewerId, c, groupId, isRestricted(viewerId, c));
    }

    @Override
    public List<UUID> enrolledWhoSeeGroup(UUID courseId, UUID groupId) {
        CourseView c = courses.require(courseId);
        if (groupId == null || NO_GROUP.equals(groupId) || !inCourse(groupId, c)) return List.of();
        Set<UUID> out = new LinkedHashSet<>(jdbc.sql("""
                SELECT DISTINCT m.user_id FROM course_group_member m
                WHERE m.group_id = :group AND EXISTS (SELECT 1 FROM enrollment e WHERE e.course_id = :course AND e.user_id = m.user_id AND e.effective)
                ORDER BY m.user_id""").param("group", groupId).param("course", c.id()).query(UUID.class).list());
        List<String> teacherRoles = rolesOf("EDITING_TEACHER", "TEACHER");
        if (teacherRoles.isEmpty()) return List.copyOf(out);
        // Docentes con matrícula vigente que no son del paralelo: lo ven si son personal y no están restringidos (misma regla que seesGroup).
        List<UUID> teachers = jdbc.sql("SELECT DISTINCT e.user_id FROM enrollment e WHERE e.course_id = :course AND e.effective AND e.role_code IN (:roles)"
                + " AND NOT EXISTS (SELECT 1 FROM course_group_member m WHERE m.group_id = :group AND m.user_id = e.user_id) ORDER BY e.user_id")
                .param("course", c.id()).param("roles", teacherRoles).param("group", groupId).query(UUID.class).list();
        if (teachers.isEmpty()) return List.copyOf(out);
        boolean separate = SEPARATE.equals(c.groupMode());
        Set<UUID> inAnyGroup = separate ? new LinkedHashSet<>(jdbc.sql("SELECT DISTINCT user_id FROM course_group_member WHERE course_id = :course")
                .param("course", c.id()).query(UUID.class).list()) : Set.of();
        for (UUID teacher : teachers) {
            boolean staff = permissions.has(teacher, Capabilities.ENROL_VIEW, c.nodeId()) || permissions.has(teacher, Capabilities.ASSIGNMENT_GRADE, c.nodeId());
            boolean restricted = separate && inAnyGroup.contains(teacher) && !permissions.has(teacher, Capabilities.GROUP_ACCESS_ALL, c.nodeId());
            if (staff && !restricted) out.add(teacher);
        }
        return List.copyOf(out);
    }

    // ================================================================== uso interno del módulo (la restricción ya resuelta)

    /** La regla de {@link CourseGroups#isRestricted}: la resuelve una vez quien ya tiene el curso a mano. */
    public boolean isRestricted(UUID viewerId, CourseView c) {
        if (!SEPARATE.equals(c.groupMode())) return false;
        if (permissions.has(viewerId, Capabilities.GROUP_ACCESS_ALL, c.nodeId())) return false;
        List<String> teacherRoles = rolesOf("EDITING_TEACHER", "TEACHER");
        if (teacherRoles.isEmpty()) return false;
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM enrollment e WHERE e.course_id = :course AND e.user_id = :user
                              AND e.effective AND e.role_code IN (:roles))
                   AND EXISTS(SELECT 1 FROM course_group_member m WHERE m.course_id = :course AND m.user_id = :user)""")
                .param("course", c.id()).param("user", viewerId).param("roles", teacherRoles).query(Boolean.class).single();
    }

    /** Como {@link CourseGroups#seesGroup}, con la restricción de quien mira ya resuelta. */
    public boolean seesGroup(UUID viewerId, CourseView c, UUID groupId, boolean restricted) {
        if (groupId == null || NO_GROUP.equals(groupId)) return false;
        if (!inCourse(groupId, c)) return false;
        boolean member = jdbc.sql("SELECT EXISTS(SELECT 1 FROM course_group_member WHERE group_id = :group AND user_id = :user)")
                .param("group", groupId).param("user", viewerId).query(Boolean.class).single();
        if (member) return true;
        boolean staff = permissions.has(viewerId, Capabilities.ENROL_VIEW, c.nodeId())
                || permissions.has(viewerId, Capabilities.ASSIGNMENT_GRADE, c.nodeId());
        return staff && !restricted;       // un restringido solo ve los suyos, y esos ya eran «miembro»
    }

    private boolean inCourse(UUID groupId, CourseView c) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM course_group WHERE id = :group AND course_id = :course)")
                .param("group", groupId).param("course", c.id()).query(Boolean.class).single();
    }

    /**
     * De estas personas, las que quien mira puede ver, sin mirar el estado de su matrícula (para listas que también muestran
     * suspendidos). Sin restricción, todas; con ella, las que comparten algún paralelo con quien mira.
     */
    public Set<UUID> visibleAmong(UUID viewerId, CourseView c, boolean restricted, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return Set.of();
        if (!restricted) return new LinkedHashSet<>(userIds);
        return new LinkedHashSet<>(jdbc.sql("SELECT DISTINCT u.user_id FROM course_group_member u WHERE u.course_id = :course AND u.user_id IN (:users)"
                + sharesAGroup("u.user_id")).param("course", c.id()).param("users", List.copyOf(userIds)).param("viewer", viewerId)
                .query(UUID.class).list());
    }

    /** Condición de SQL: la persona de la columna comparte algún paralelo del curso con {@code :viewer}. */
    private static String sharesAGroup(String userColumn) {
        return " AND EXISTS (SELECT 1 FROM course_group_member s JOIN course_group_member v ON v.group_id = s.group_id"
                + " WHERE s.course_id = :course AND s.user_id = " + userColumn + " AND v.user_id = :viewer)";
    }

    /**
     * Estudiantes con matrícula vigente (la misma definición que {@code Enrollments.enrolledStudentIds}), acotados a los
     * paralelos de quien mira si está restringido, y luego a {@code group}. {@code only} reduce la consulta a una persona.
     */
    private List<UUID> students(UUID viewerId, CourseView c, boolean restricted, UUID group, UUID only) {
        List<String> studentRoles = rolesOf("STUDENT");
        if (studentRoles.isEmpty()) return List.of();
        StringBuilder sql = new StringBuilder("""
                SELECT DISTINCT e.user_id FROM enrollment e
                WHERE e.course_id = :course AND e.effective AND e.role_code IN (:roles)""");
        if (only != null) sql.append(" AND e.user_id = :only");
        if (restricted) sql.append(sharesAGroup("e.user_id"));
        if (NO_GROUP.equals(group)) {
            sql.append(" AND NOT EXISTS (SELECT 1 FROM course_group_member n WHERE n.course_id = e.course_id AND n.user_id = e.user_id)");
        } else if (group != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM course_group_member g WHERE g.course_id = e.course_id AND g.user_id = e.user_id AND g.group_id = :group)");
        }
        sql.append(" ORDER BY e.user_id");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("course", c.id()).param("roles", studentRoles);
        if (only != null) spec = spec.param("only", only);
        if (restricted) spec = spec.param("viewer", viewerId);
        if (group != null && !NO_GROUP.equals(group)) spec = spec.param("group", group);
        return spec.query(UUID.class).list();
    }

    private List<String> rolesOf(String... archetypes) {
        List<String> wanted = List.of(archetypes);
        Predicate<RoleView> match = r -> wanted.contains(r.archetype());
        return permissions.courseRoles().stream().filter(match).map(RoleView::code).toList();
    }

    private static GroupRef ref(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new GroupRef(rs.getObject("id", UUID.class), rs.getString("name"));
    }
}
