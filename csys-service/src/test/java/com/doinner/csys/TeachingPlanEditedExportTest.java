package com.doinner.csys;

import com.doinner.common.core.context.SecurityContextHolder;
import com.doinner.common.core.utils.SpringUtils;
import com.doinner.common.redis.service.RedisService;
import com.doinner.csys.dao.*;
import com.doinner.csys.domain.*;
import com.doinner.csys.domain.vo.CourseVo;
import com.doinner.csys.domain.vo.CourseKnowledgeUnitVo;
import com.doinner.csys.domain.vo.CourseKnowledgePointVo;
import com.doinner.csys.domain.vo.TeachingPlanSchemeVo;
import com.doinner.csys.domain.vo.TeachingPlanImportPreviewVo;
import com.doinner.csys.domain.vo.TeachingPlanImportResultVo;
import com.doinner.csys.entity.csys.CourseTeachingPlanGenerator;
import com.doinner.csys.entity.csys.model.CourseTeachingPlanModel;
import com.doinner.csys.permission.CoursePermissionService;
import com.doinner.csys.service.IKnowledgeUnitService;
import com.doinner.csys.service.TeachingPlanModuleService;
import com.doinner.csys.service.impl.TeachingPlanServiceImpl;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 直接编辑生产生成器输出的 docx，再走预检和覆盖导入。只模拟外部依赖和数据库边界。 */
class TeachingPlanEditedExportTest {
    private final TeachingPlanServiceImpl service = new TeachingPlanServiceImpl();
    private final CourseTeachingPlanModel model = new CourseTeachingPlanModel();
    private final CourseVo course = new CourseVo();
    private Object previousBeans;

    @BeforeEach
    void setup() {
        previousBeans = ReflectionTestUtils.getField(SpringUtils.class, "beanFactory");
        ConfigurableListableBeanFactory beans = mock(ConfigurableListableBeanFactory.class);
        when(beans.getBean(RedisService.class)).thenReturn(mock(RedisService.class));
        ReflectionTestUtils.setField(SpringUtils.class, "beanFactory", beans);
        SecurityContextHolder.setUserName("edited-export");
        for (Field field : TeachingPlanServiceImpl.class.getDeclaredFields()) {
            if (field.getType().getName().startsWith("com.doinner.csys.dao.")) {
                ReflectionTestUtils.setField(service, field.getName(), mock(field.getType()));
            }
        }
        ReflectionTestUtils.setField(service, "coursePermissions", mock(CoursePermissionService.class));
        ReflectionTestUtils.setField(service, "knowledgeUnitService", mock(IKnowledgeUnitService.class));
        TeachingPlanModuleService modules = mock(TeachingPlanModuleService.class);
        when(modules.isPublicFoundationCourse(1L)).thenReturn(true);
        when(modules.isGeneralSubjectModuleCourse(1L)).thenReturn(true);
        ReflectionTestUtils.setField(service, "teachingPlanModuleService", modules);
        when(mapper(CourseMapper.class).selectCourseById(1L)).thenReturn(course);
        TeachingPlan existing = new TeachingPlan();
        existing.setId(70L);
        when(mapper(TeachingPlanMapper.class).selectBySourceCourseIdAndPlanType(eq(1L), anyInt())).thenReturn(existing);
        when(mapper(TeachingPlanObjectiveMapper.class).insert(any())).thenAnswer(call -> {
            call.<TeachingPlanObjective>getArgument(0).setId(81L);
            return 1;
        });
        when(mapper(TeachingPlanAssessmentMapper.class).insert(any())).thenAnswer(call -> {
            call.<TeachingPlanAssessment>getArgument(0).setId(82L);
            return 1;
        });
        when(mapper(TeachingPlanPracticeItemMapper.class).insert(any())).thenAnswer(call -> {
            call.<TeachingPlanPracticeItem>getArgument(0).setId(83L);
            return 1;
        });
        model.setCourseName("数据分析");
    }

    private <T> T mapper(Class<T> type) {
        String name = java.beans.Introspector.decapitalize(type.getSimpleName());
        return type.cast(ReflectionTestUtils.getField(service, name));
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtils.class, "beanFactory", previousBeans);
        SecurityContextHolder.remove();
    }

    private static XWPFTable table(XWPFDocument doc, String header) {
        return doc.getTables().stream().filter(t -> t.getRow(0).getTableCells().stream()
                .anyMatch(c -> header.equals(c.getText()))).findFirst().orElseThrow(() -> new AssertionError(header));
    }

    private static void edit(XWPFTable t, int row, int col, String value) {
        XWPFTableCell cell = t.getRow(row).getCell(col);
        cell.getParagraphs().get(0).getRuns().get(0).setText(value, 0);
    }

    private TeachingPlanImportResultVo roundTrip(int docType, int planType, Consumer<XWPFDocument> edits) throws Exception {
        course.setType(String.valueOf(docType));
        model.setDocType(docType);
        MockMultipartFile file;
        try (InputStream in = new CourseTeachingPlanGenerator().generate(model);
             XWPFDocument doc = new XWPFDocument(in);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            edits.accept(doc);
            doc.write(out);
            file = new MockMultipartFile("file", "edited.docx", "application/octet-stream", out.toByteArray());
        }
        TeachingPlanImportPreviewVo preview = service.previewImportWord(1L, planType, file);
        assertTrue(preview.isCanImport(), () -> preview.getIssues().stream().map(i -> i.getMessage()).collect(Collectors.joining("\n")));
        verify(mapper(TeachingPlanMapper.class), never()).updateById(any());
        TeachingPlanImportResultVo result = service.importWord(1L, planType, file);
        assertEquals(70L, result.getPlanId());
        assertFalse(result.getCreatedPlan());
        assertFalse(result.getIssues().stream().anyMatch(i -> "ERROR".equals(i.getSeverity())));
        verify(mapper(TeachingPlanMapper.class)).updateById(argThat(p -> p.getId().equals(70L)));
        return result;
    }

    @Test
    void courseKeepsEditedTextAndRebindsBothRenamedRowsUsingNewIds() throws Exception {
        TeachingPlanObjective goal = new TeachingPlanObjective();
        goal.setId(1L);
        goal.setObjectiveTypeName("知识目标");
        goal.setObjectiveTypeCode("knowledge");
        goal.setContent("原目标");
        goal.setWeight(BigDecimal.ONE);
        model.setObjectives(List.of(goal));
        TeachingPlanAssessment exam = new TeachingPlanAssessment();
        exam.setId(1L);
        exam.setAssessmentItem("原考核项");
        exam.setAssessmentCategory(1);
        exam.setWeight(BigDecimal.ONE);
        model.setAssessments(List.of(exam));
        TeachingPlanObjectiveAssessment link = new TeachingPlanObjectiveAssessment();
        link.setObjectiveId(1L);
        link.setAssessmentId(1L);
        link.setWeight(BigDecimal.ONE);
        model.setObjectiveAssessments(List.of(link));
        TeachingPlanSection overview = new TeachingPlanSection();
        overview.setSectionTitle("课程定位");
        overview.setContent("基础课");
        model.setSections(List.of(overview));
        TeachingPlanImportResultVo result = roundTrip(1, 1, doc -> {
            edit(table(doc, "目标类型"), 1, 1, "改后的目标");
            edit(table(doc, "考核项目"), 1, 1, "综合报告");
            edit(table(doc, "课程目标权重"), 2, 1, "１％");
            edit(table(doc, "专题"), 1, 0, "专题一");
            edit(table(doc, "专题"), 1, 1, "数据清洗");
            edit(table(doc, "专题"), 1, 2, "２学时");
        });
        assertEquals(1, result.getSuccessCounts().get("objectiveAssessment"));
        verify(mapper(TeachingPlanSectionMapper.class)).insert(argThat(s -> "基础课".equals(s.getContent())));
        verify(mapper(TeachingPlanContentMapper.class)).insert(argThat(c -> new BigDecimal("2").equals(c.getHours())));
        verify(mapper(TeachingPlanObjectiveMapper.class)).insert(argThat(o -> "改后的目标".equals(o.getContent())));
        verify(mapper(TeachingPlanObjectiveAssessmentMapper.class)).insertBatch(argThat(rows -> rows.size() == 1
                && rows.get(0).getObjectiveId().equals(81L) && rows.get(0).getAssessmentId().equals(82L)
                && "综合报告".equals(rows.get(0).getAssessmentItem())
                && new BigDecimal("0.01").compareTo(rows.get(0).getWeight()) == 0));
    }

    @Test
    void experimentMergesRenamedProjectWithItsEditedArrangementAndDetails() throws Exception {
        TeachingPlanPracticeItem item = new TeachingPlanPracticeItem();
        item.setId(33L);
        item.setItemType(1);
        item.setName("原实验");
        item.setHours(BigDecimal.ONE);
        model.setPracticeItems(List.of(item));
        TeachingPlanPracticeItemDetail detail = new TeachingPlanPracticeItemDetail();
        detail.setDetailType("purpose_task");
        detail.setContent("原目的");
        model.setItemDetailMap(Map.of(33L, List.of(detail)));
        TeachingPlanImportResultVo result = roundTrip(3, 2, doc -> {
            edit(table(doc, "项目名称"), 1, 1, "统计实验");
            edit(table(doc, "项目名称"), 1, 3, "计算均值");
            edit(table(doc, "分组情况"), 1, 2, "3.5");
        });
        assertEquals(1, result.getSuccessCounts().get("practiceItem"));
        verify(mapper(TeachingPlanPracticeItemMapper.class)).insert(argThat(p -> "统计实验".equals(p.getName())
                && new BigDecimal("3.5").equals(p.getHours())));
        verify(mapper(TeachingPlanPracticeItemDetailMapper.class)).insert(argThat(d -> "计算均值".equals(d.getContent())
                && d.getItemId().equals(83L)));
    }

    @Test
    void trainingSubjectAllowsFillingEmptyExportAndMultipleParagraphs() throws Exception {
        roundTrip(2, 3, doc -> {
            edit(table(doc, "训练目的"), 1, 0, "理解统计方法");
            XWPFTable content = table(doc, "模块");
            edit(content, 1, 0, "模块一");
            edit(content, 1, 1, "第一段");
            content.getRow(1).getCell(1).addParagraph().createRun().setText("第二段");
            edit(content, 1, 2, "练习操作");
            edit(table(doc, "组织方式"), 2, 1, "实施");
            edit(table(doc, "组织方式"), 2, 2, "分组");
        });
        verify(mapper(TeachingPlanTrainingPurposeMapper.class)).insert(argThat(p -> "理解统计方法".equals(p.getPurpose())));
        verify(mapper(TeachingPlanContentMapper.class)).insert(argThat(c -> "第一段\n第二段".equals(c.getContent())
                && "练习操作".equals(c.getPurpose())));
        verify(mapper(TeachingPlanProcessStepMapper.class)).insert(argThat(s -> "分组".equals(s.getRequirement())));
    }

    @Test
    void mergedFormativeRowsNeverInheritThePreviousFinalExam() throws Exception {
        List<TeachingPlanAssessment> exams = new ArrayList<>();
        for (String name : List.of("期末考试", "作业", "随堂测试")) {
            TeachingPlanAssessment exam = new TeachingPlanAssessment();
            exam.setId(10L + exams.size());
            exam.setAssessmentCategory(exams.isEmpty() ? 1 : 2);
            exam.setAssessmentItem(name);
            exams.add(exam);
        }
        model.setAssessments(exams);
        roundTrip(1, 1, doc -> edit(table(doc, "考核项目"), 2, 0, "形 成 性考核"));
        verify(mapper(TeachingPlanAssessmentMapper.class)).insert(argThat(a ->
                "期末考试".equals(a.getAssessmentItem()) && Integer.valueOf(1).equals(a.getAssessmentCategory())));
        verify(mapper(TeachingPlanAssessmentMapper.class), times(2)).insert(argThat(a ->
                List.of("作业", "随堂测试").contains(a.getAssessmentItem()) && Integer.valueOf(2).equals(a.getAssessmentCategory())));
    }

    @Test
    void knowledgeRowKeepsItsSchemeAndLinksToCurrentPointAndReinsertedChapter() throws Exception {
        multipleSchemes();
        CourseKnowledgePointVo point = new CourseKnowledgePointVo();
        point.setName("海洋与人类");
        point.setId(12L);
        CourseKnowledgeUnitVo unit = new CourseKnowledgeUnitVo();
        unit.setId(11L);
        unit.setName("绪论");
        unit.setKnowledgePoints(List.of(point));
        model.setKnowledgeUnits(List.of(unit));
        IKnowledgeUnitService knowledge = (IKnowledgeUnitService) ReflectionTestUtils.getField(service, "knowledgeUnitService");
        when(knowledge.listByCourseId(1L)).thenReturn(model.getKnowledgeUnits());
        TeachingPlanContent chapter = new TeachingPlanContent();
        chapter.setTitle("第一专题");
        chapter.setContent("绪论");
        model.setContents(List.of(chapter));
        when(mapper(TeachingPlanContentMapper.class).insert(any())).thenAnswer(call -> {
            call.<TeachingPlanContent>getArgument(0).setId(97L);
            return 1;
        });
        TeachingPlanTargetDesign design = new TeachingPlanTargetDesign();
        design.setSchemeId(40L);
        design.setDesignTypeName("知识目标");
        design.setKnowledgeUnitId(11L);
        design.setKnowledgePointId(12L);
        design.setContentText("第一专题");
        model.setTargetDesigns(List.of(design));
        roundTrip(1, 1, doc -> {
            XWPFTable t = table(doc, "知识单元");
            edit(t, 1, 0, "绪　论");
            edit(t, 1, 3, "第一 专题");
        });
        verify(mapper(TeachingPlanTargetDesignMapper.class)).insert(argThat(d ->
                Long.valueOf(40).equals(d.getSchemeId()) && Long.valueOf(11).equals(d.getKnowledgeUnitId())
                && Long.valueOf(12).equals(d.getKnowledgePointId()) && "[97]".equals(d.getContentIds())
                && "第一 专题".equals(d.getContentText())));
    }

    private void multipleSchemes() {
        TeachingPlanModuleService modules = (TeachingPlanModuleService)
                ReflectionTestUtils.getField(service, "teachingPlanModuleService");
        when(modules.isPublicFoundationCourse(1L)).thenReturn(false);
        when(modules.isGeneralSubjectModuleCourse(1L)).thenReturn(false);
        TeachingPlanSchemeVo a = new TeachingPlanSchemeVo();
        a.setSchemeId(30L);
        a.setSchemeName("A");
        TeachingPlanSchemeVo b = new TeachingPlanSchemeVo();
        b.setSchemeId(40L);
        b.setSchemeName("B");
        when(modules.listSchemes(1L)).thenReturn(List.of(a, b));
    }

    @Test
    void experimentWithOnlyOnePopulatedSchemeKeepsItsOwnerAfterEditing() throws Exception {
        multipleSchemes();
        TeachingPlanTaskBackground background = new TeachingPlanTaskBackground();
        background.setBackgroundDesc("实验背景");
        background.setTechnicalGoal("熟悉方法");
        background.setAbilityGoal("整理数据");
        var group = new CourseTeachingPlanModel.SchemeTaskBackgroundGroup();
        group.setSchemeId(40L);
        group.setTaskBackgrounds(List.of(background));
        model.setSchemeTaskBackgroundGroups(List.of(group));
        roundTrip(3, 2, doc -> edit(table(doc, "技术目标"), 1, 1, "对比不同方法"));
        verify(mapper(TeachingPlanTaskBackgroundMapper.class)).insert(argThat(b ->
                b.getSchemeId().equals(40L) && "对比不同方法".equals(b.getTechnicalGoal())));
    }

    @Test
    void trainingWithOnlyOnePopulatedSchemeKeepsItsOwnerAfterEditing() throws Exception {
        multipleSchemes();
        TeachingPlanTrainingPurpose purpose = new TeachingPlanTrainingPurpose();
        purpose.setPurpose("原目的");
        var group = new CourseTeachingPlanModel.SchemeTrainingPurposeGroup();
        group.setSchemeId(40L);
        group.setPurposes(List.of(purpose));
        model.setSchemeTrainingPurposeGroups(List.of(group));
        roundTrip(2, 3, doc -> edit(table(doc, "训练目的"), 1, 0, "新目的"));
        verify(mapper(TeachingPlanTrainingPurposeMapper.class)).insert(argThat(p ->
                p.getSchemeId().equals(40L) && "新目的".equals(p.getPurpose())));
    }

    @Test
    void projectRetainsEditedStepsAndOutcomeFromEmptyTemplate() throws Exception {
        roundTrip(4, 4, doc -> {
            XWPFTable steps = table(doc, "团队规模");
            edit(steps, 3, 1, "验收");
            edit(steps, 3, 2, "答辩");
            XWPFTable outcomes = table(doc, "成果类型");
            edit(outcomes, 1, 1, "报告");
            edit(outcomes, 1, 3, "100%");
        });
        verify(mapper(TeachingPlanMapper.class)).updateById(argThat(plan -> plan.getScoreRule() == null));
        verify(mapper(TeachingPlanProcessStepMapper.class)).insert(argThat(s -> "验收".equals(s.getStepName())
                && "答辩".equals(s.getRequirement())));
        verify(mapper(TeachingPlanAssessmentMapper.class)).insert(argThat(a -> "报告".equals(a.getAssessmentItem())
                && a.getOutcomeType().equals(1) && a.getWeight().compareTo(BigDecimal.ONE) == 0));
    }
}

