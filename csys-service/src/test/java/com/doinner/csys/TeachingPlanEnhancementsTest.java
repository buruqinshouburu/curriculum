package com.doinner.csys;

import com.doinner.common.core.context.SecurityContextHolder;
import com.doinner.csys.dao.*;
import com.doinner.csys.domain.*;
import com.doinner.csys.domain.vo.CourseVo;
import com.doinner.csys.domain.vo.TeachingPlanObjectiveBatchSaveVo;
import com.doinner.csys.domain.vo.TeachingPlanObjectiveSaveVo;
import com.doinner.csys.permission.CoursePermissionService;
import com.doinner.csys.permission.CourseResource;
import com.doinner.csys.service.impl.TeachingPlanModuleServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TeachingPlanEnhancementsTest {

    private TeachingPlanModuleServiceImpl service;
    private TeachingPlanMapper planMapper;
    private CourseMapper courseMapper;
    private TeachingPlanObjectiveMapper objectiveMapper;
    private TeachingPlanObjectiveRefMapper objectiveRefMapper;
    private TeachingPlanObjectiveAssessmentMapper assessmentMapper;
    private TeachingPlanTargetDesignMapper targetDesignMapper;
    private CoursePermissionService permissions;

    @BeforeEach
    void setup() {
        SecurityContextHolder.setUserId("10");
        SecurityContextHolder.setUserName("tester");
        service = new TeachingPlanModuleServiceImpl();
        planMapper = mock(TeachingPlanMapper.class);
        courseMapper = mock(CourseMapper.class);
        objectiveMapper = mock(TeachingPlanObjectiveMapper.class);
        objectiveRefMapper = mock(TeachingPlanObjectiveRefMapper.class);
        assessmentMapper = mock(TeachingPlanObjectiveAssessmentMapper.class);
        targetDesignMapper = mock(TeachingPlanTargetDesignMapper.class);
        permissions = mock(CoursePermissionService.class);

        ReflectionTestUtils.setField(service, "teachingPlanMapper", planMapper);
        ReflectionTestUtils.setField(service, "courseMapper", courseMapper);
        ReflectionTestUtils.setField(service, "teachingPlanObjectiveMapper", objectiveMapper);
        ReflectionTestUtils.setField(service, "teachingPlanObjectiveRefMapper", objectiveRefMapper);
        ReflectionTestUtils.setField(service, "teachingPlanObjectiveAssessmentMapper", assessmentMapper);
        ReflectionTestUtils.setField(service, "teachingPlanTargetDesignMapper", targetDesignMapper);
        ReflectionTestUtils.setField(service, "targetDesignPermissions", permissions);
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.remove();
    }

    @Test
    void electiveCourseCanSaveObjectivesWithoutGraduationRefsAndWithoutScheme() {
        TeachingPlan plan = plan(100L, 1000L, 1);
        CourseVo elective = new CourseVo();
        elective.setId(1000L);
        elective.setCourseAttr("3");
        elective.setUnifiedCourse(0);
        when(planMapper.selectById(100L)).thenReturn(plan);
        when(courseMapper.selectCourseById(1000L)).thenReturn(elective);
        when(objectiveMapper.selectByPlanAndScheme(100L, null, true)).thenReturn(Collections.emptyList());

        TeachingPlanObjectiveBatchSaveVo batch = new TeachingPlanObjectiveBatchSaveVo();
        batch.setPlanId(100L);
        batch.setSchemeId(null);
        batch.setObjectives(Collections.singletonList(objectiveRow(null, "1", "掌握基础知识", new BigDecimal("1.00"), null)));

        assertDoesNotThrow(() -> service.saveObjectivesBatch(batch));
        verify(objectiveMapper).insert(argThat(o -> "掌握基础知识".equals(o.getContent()) && o.getSchemeId() == null));
    }

    @Test
    void sharedGroupKeyCountsWeightOnceTowardSumOfOne() {
        TeachingPlan plan = plan(101L, 1001L, 1);
        CourseVo course = new CourseVo();
        course.setId(1001L);
        course.setUnifiedCourse(1);
        when(planMapper.selectById(101L)).thenReturn(plan);
        when(courseMapper.selectCourseById(1001L)).thenReturn(course);
        when(objectiveMapper.selectByPlanAndScheme(101L, null, true)).thenReturn(Collections.emptyList());

        TeachingPlanObjectiveBatchSaveVo batch = new TeachingPlanObjectiveBatchSaveVo();
        batch.setPlanId(101L);
        batch.setObjectives(Arrays.asList(
                objectiveRow(null, "1", "知识目标1", new BigDecimal("0.60"), "grp-1"),
                objectiveRow(null, "1", "知识目标2", new BigDecimal("0.60"), "grp-1"),
                objectiveRow(null, "2", "能力目标1", new BigDecimal("0.40"), null)
        ));

        assertDoesNotThrow(() -> service.saveObjectivesBatch(batch));
        verify(objectiveMapper, times(3)).insert(any(TeachingPlanObjective.class));
    }

    @Test
    void sharedGroupKeyRejectsMismatchedWeights() {
        TeachingPlan plan = plan(102L, 1002L, 1);
        CourseVo course = new CourseVo();
        course.setId(1002L);
        course.setUnifiedCourse(1);
        when(planMapper.selectById(102L)).thenReturn(plan);
        when(courseMapper.selectCourseById(1002L)).thenReturn(course);

        TeachingPlanObjectiveBatchSaveVo batch = new TeachingPlanObjectiveBatchSaveVo();
        batch.setPlanId(102L);
        batch.setObjectives(Arrays.asList(
                objectiveRow(null, "1", "知识目标1", new BigDecimal("0.60"), "grp-1"),
                objectiveRow(null, "1", "知识目标2", new BigDecimal("0.40"), "grp-1")
        ));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.saveObjectivesBatch(batch));
        assertTrue(ex.getMessage().contains("权重必须一致"));
    }

    @Test
    void deletingObjectiveCleans07AndRemovesOnlyDeletedObjectiveFrom06KeepingKnowledgePoint() {
        TeachingPlan plan = plan(200L, 2000L, 1);
        CourseVo course = new CourseVo();
        course.setId(2000L);
        course.setUnifiedCourse(1);
        when(planMapper.selectById(200L)).thenReturn(plan);
        when(courseMapper.selectCourseById(2000L)).thenReturn(course);

        TeachingPlanObjective objA = new TeachingPlanObjective();
        objA.setId(10L);
        objA.setPlanId(200L);
        objA.setContent("目标A");
        TeachingPlanObjective objB = new TeachingPlanObjective();
        objB.setId(20L);
        objB.setPlanId(200L);
        objB.setContent("目标B");

        when(objectiveMapper.selectByPlanAndScheme(200L, null, true)).thenReturn(Arrays.asList(objA, objB));
        when(objectiveMapper.selectByPlanAndScheme(200L, null, false)).thenReturn(Collections.singletonList(objB));

        // 06 design 1: single objective A -> should be cleared (row NOT deleted)
        TeachingPlanTargetDesign d1 = new TeachingPlanTargetDesign();
        d1.setId(501L);
        d1.setPlanId(200L);
        d1.setDesignTypeCode("1");
        d1.setObjectiveId(10L);
        d1.setObjectiveIds("[10]");
        d1.setObjectiveText("目标A");
        d1.setKnowledgePointName("知识点a");

        // 06 design 2: multi-select [A, B] -> should keep B only
        TeachingPlanTargetDesign d2 = new TeachingPlanTargetDesign();
        d2.setId(502L);
        d2.setPlanId(200L);
        d2.setDesignTypeCode("2");
        d2.setObjectiveId(10L);
        d2.setObjectiveIds("[10,20]");
        d2.setObjectiveText("目标A；目标B");

        when(targetDesignMapper.selectByPlanId(200L)).thenReturn(Arrays.asList(d1, d2));

        TeachingPlanObjectiveBatchSaveVo batch = new TeachingPlanObjectiveBatchSaveVo();
        batch.setPlanId(200L);
        batch.setObjectives(Collections.singletonList(objectiveRow(20L, "1", "目标B", new BigDecimal("1.00"), null)));

        service.saveObjectivesBatch(batch);

        verify(objectiveMapper).deleteById(10L);
        verify(assessmentMapper).deleteByObjectiveIds(eq(200L), eq(Collections.singletonList(10L)));
        verify(targetDesignMapper, never()).deleteById(anyLong());

        ArgumentCaptor<TeachingPlanTargetDesign> captor = ArgumentCaptor.forClass(TeachingPlanTargetDesign.class);
        verify(targetDesignMapper, times(2)).updateById(captor.capture());
        List<TeachingPlanTargetDesign> patches = captor.getAllValues();

        TeachingPlanTargetDesign p1 = patches.stream().filter(p -> Long.valueOf(501L).equals(p.getId())).findFirst().orElseThrow();
        assertNull(p1.getObjectiveId());
        assertNull(p1.getObjectiveIds());
        assertEquals("", p1.getObjectiveText());
        assertTrue(p1.isObjectiveIdSpecified());
        assertTrue(p1.isObjectiveIdsSpecified());

        TeachingPlanTargetDesign p2 = patches.stream().filter(p -> Long.valueOf(502L).equals(p.getId())).findFirst().orElseThrow();
        assertEquals(20L, p2.getObjectiveId());
        assertEquals("[20]", p2.getObjectiveIds());
        assertEquals("目标B", p2.getObjectiveText());
    }

    @Test
    void saveKnowledgeDesignsBatchNormalizesMultiSelectTeachingLinkAndValidatesAllObjectiveIds() {
        TeachingPlanTargetDesign row = new TeachingPlanTargetDesign();
        row.setPlanId(300L);
        row.setDesignTypeCode("1");
        row.setObjectiveIds("[11,22]");
        row.setObjectiveText("知识目标1；知识目标2");
        row.setTeachingLink("1, 2、1");
        row.setTeachingMethod("1,2");
        row.setLearningMethod("3");
        when(targetDesignMapper.insert(any(TeachingPlanTargetDesign.class))).thenAnswer(inv -> {
            TeachingPlanTargetDesign d = inv.getArgument(0);
            d.setId(901L);
            return 1;
        });

        List<Long> ids = service.saveKnowledgeDesignsBatch(300L, Collections.singletonList(row));

        assertEquals(Collections.singletonList(901L), ids);
        assertEquals("1、2", row.getTeachingLink());
        assertEquals(11L, row.getObjectiveId());
        assertEquals("[11,22]", row.getObjectiveIds());
        verify(permissions).requireSamePlan(CourseResource.OBJECTIVE, 11L, 300L);
        verify(permissions).requireSamePlan(CourseResource.OBJECTIVE, 22L, 300L);
    }

    private TeachingPlan plan(Long id, Long sourceCourseId, Integer planType) {
        TeachingPlan p = new TeachingPlan();
        p.setId(id);
        p.setSourceCourseId(sourceCourseId);
        p.setPlanType(planType);
        return p;
    }

    private TeachingPlanObjectiveSaveVo objectiveRow(Long id, String typeCode, String content, BigDecimal weight, String groupKey) {
        TeachingPlanObjectiveSaveVo vo = new TeachingPlanObjectiveSaveVo();
        TeachingPlanObjective obj = new TeachingPlanObjective();
        obj.setId(id);
        obj.setObjectiveTypeCode(typeCode);
        obj.setObjectiveTypeName("1".equals(typeCode) ? "知识目标" : "能力目标");
        obj.setContent(content);
        obj.setWeight(weight);
        obj.setGroupKey(groupKey);
        vo.setObjective(obj);
        vo.setRefs(Collections.emptyList());
        return vo;
    }
}
