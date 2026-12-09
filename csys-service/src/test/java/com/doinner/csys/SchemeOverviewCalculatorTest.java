package com.doinner.csys;

import com.doinner.csys.domain.Course;
import com.doinner.csys.domain.CourseRefGraduation;
import com.doinner.csys.domain.StandardGraduation;
import com.doinner.csys.domain.vo.DirectionVo;
import com.doinner.csys.domain.vo.KnowledgeCheckLogVo;
import com.doinner.csys.domain.vo.TrainingSchemeVo;
import com.doinner.csys.entity.csys.model.DictContent;
import com.doinner.csys.utils.SchemeOverviewCalculator;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class SchemeOverviewCalculatorTest {

    private static StandardGraduation grad(Long id, Long parentId) {
        StandardGraduation g = new StandardGraduation();
        g.setId(id);
        g.setParentId(parentId);
        return g;
    }

    private static Course course(Long id, String type, String attr, Long majorId, Long subMajorId, Long directionId, String module) {
        Course c = new Course();
        c.setId(id);
        c.setType(type);
        c.setCourseAttr(attr);
        c.setMajorId(majorId);
        c.setSubMajorId(subMajorId);
        c.setDirectionId(directionId);
        c.setCourseModule(module);
        return c;
    }

    private static CourseRefGraduation ref(Long courseId, Long graduationId) {
        CourseRefGraduation r = new CourseRefGraduation();
        r.setCourseId(courseId);
        r.setGraduationId(graduationId);
        return r;
    }

    @Test
    void resolvesDirectionsUnderMajorAndKeepsPlainMajorWithoutDirections() {
        TrainingSchemeVo scheme = new TrainingSchemeVo();
        scheme.setMajorId(10L);
        scheme.setSubMajorIds(Arrays.asList(101L, 102L));
        DirectionVo d1 = new DirectionVo();
        d1.setId(1011L);
        d1.setParentId(101L);
        DirectionVo d2 = new DirectionVo();
        d2.setId(1012L);
        d2.setParentId(101L);
        scheme.setDirectionList(Arrays.asList(d1, d2));

        List<SchemeOverviewCalculator.ScopeKey> scopes = SchemeOverviewCalculator.resolveSchemeScopes(scheme);
        assertEquals(3, scopes.size());
        assertEquals(101L, scopes.get(0).getSubMajorId());
        assertEquals(1011L, scopes.get(0).getDirectionId());
        assertEquals(101L, scopes.get(1).getSubMajorId());
        assertEquals(1012L, scopes.get(1).getDirectionId());
        assertEquals(102L, scopes.get(2).getSubMajorId());
        assertNull(scopes.get(2).getDirectionId());
    }

    @Test
    void computesLeafOnlyGraduationCoverageAndRequiredCourseSupport() {
        // Tree: 1 -> 11, 12; 2 -> 21. Leaves = {11, 12, 21} (3 leaves)
        List<StandardGraduation> graduations = Arrays.asList(
                grad(1L, 0L),
                grad(11L, 1L),
                grad(12L, 1L),
                grad(2L, 0L),
                grad(21L, 2L)
        );
        // Courses:
        // 100: required course (type=1, attr=1), bound to leaf 11 and parent 1 (parent should not be counted)
        // 101: required course (type=3, attr=1), unbound
        // 102: elective course (type=1, attr=2), bound to leaf 12 (counts for coverage, NOT for required support)
        // 103: training subject (type=2, attr=1), bound to leaf 21 (counts for coverage, NOT for required course count)
        List<Course> scopedCourses = Arrays.asList(
                course(100L, "1", "1", 10L, 101L, 1011L, DictContent.MAJOR_COURSES_SCHEDULE),
                course(101L, "3", "1", 10L, 101L, 1011L, DictContent.MAJOR_COURSES_SCHEDULE),
                course(102L, "1", "2", 10L, 101L, 1011L, DictContent.MAJOR_COURSES_SCHEDULE),
                course(103L, "2", "1", 10L, null, null, null)
        );
        List<CourseRefGraduation> bindings = Arrays.asList(
                ref(100L, 1L),   // non-leaf parent, ignored
                ref(100L, 11L),  // leaf
                ref(102L, 12L),  // leaf
                ref(103L, 21L)   // leaf
        );

        SchemeOverviewCalculator.SupportMetrics metrics =
                SchemeOverviewCalculator.computeSupportMetrics(graduations, scopedCourses, bindings);

        assertEquals(3, metrics.getGraduationCoverageNumerator());
        assertEquals(3, metrics.getGraduationCoverageDenominator());
        assertEquals(1, metrics.getRequiredSupportNumerator());
        assertEquals(2, metrics.getRequiredSupportDenominator());
    }

    @Test
    void buildsScopedCheckPairsWithoutCrossDirectionLeakage() {
        // Direction A: public 1 + dirA 2
        // Direction B: public 1 + dirB 3
        // Expected pairs: (1,2) and (1,3), NEVER (2,3)
        List<List<Long>> groups = Arrays.asList(
                Arrays.asList(1L, 2L),
                Arrays.asList(1L, 3L)
        );
        Set<Long> valid = new HashSet<>(Arrays.asList(1L, 2L, 3L));
        List<KnowledgeCheckLogVo> pairs = SchemeOverviewCalculator.buildScopedCheckPairs(groups, valid);
        List<String> keys = pairs.stream()
                .map(p -> p.getSourceCourseId() + ":" + p.getTargetCourseId())
                .collect(Collectors.toList());
        assertEquals(Arrays.asList("1:2", "1:3"), keys);
    }

    @Test
    void roundsAndResolvesPracticalCourseCreditsLikeCourseEditor() {
        assertEquals(0.0, SchemeOverviewCalculator.roundCourseCredit(0.0));
        assertEquals(1.0, SchemeOverviewCalculator.roundCourseCredit(1.25));
        assertEquals(1.5, SchemeOverviewCalculator.roundCourseCredit(1.5));
        assertEquals(2.0, SchemeOverviewCalculator.roundCourseCredit(1.75));

        Course byHours = new Course();
        com.doinner.csys.domain.CourseSchedule s1 = new com.doinner.csys.domain.CourseSchedule();
        s1.setUnit("2");
        s1.setTimeWeek(24.0); // 24 / 16 = 1.5
        byHours.setCourseScheduleList(Collections.singletonList(s1));
        assertEquals(1.5, SchemeOverviewCalculator.resolvePracticalCourseCredit(byHours));

        Course byHoursRoundDown = new Course();
        com.doinner.csys.domain.CourseSchedule s2 = new com.doinner.csys.domain.CourseSchedule();
        s2.setUnit("2");
        s2.setTimeWeek(20.0); // 20 / 16 = 1.25 -> 1.0
        byHoursRoundDown.setCourseScheduleList(Collections.singletonList(s2));
        assertEquals(1.0, SchemeOverviewCalculator.resolvePracticalCourseCredit(byHoursRoundDown));

        Course legacyRawCredit = new Course();
        legacyRawCredit.setCredit(2.75); // -> 3.0
        assertEquals(3.0, SchemeOverviewCalculator.resolvePracticalCourseCredit(legacyRawCredit));
    }
}
