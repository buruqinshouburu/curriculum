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
import com.doinner.csys.domain.vo.TeachingPlanImportIssueVo;
import com.doinner.csys.domain.vo.TeachingPlanImportPreviewVo;
import com.doinner.csys.domain.vo.TeachingPlanImportResultVo;
import com.doinner.csys.entity.csys.CourseTeachingPlanGenerator;
import com.doinner.csys.entity.csys.TeachingPlanWordImporter;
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

    @Test
    @SuppressWarnings("unchecked")
    void exportSchemeGroupsExcludeHistoricalUnquotedSchemeIds() {
        TeachingPlanSchemeVo s1 = new TeachingPlanSchemeVo();
        s1.setSchemeId(30L);
        s1.setSchemeName("2026海洋科学类培养方案");
        s1.setSchemeVersion("2026");
        TeachingPlanSchemeVo s2 = new TeachingPlanSchemeVo();
        s2.setSchemeId(40L);
        s2.setSchemeName("2026大气科学类培养方案");
        s2.setSchemeVersion("2026");
        List<TeachingPlanSchemeVo> validSchemes = List.of(s1, s2);

        TeachingPlanObjective obj1 = new TeachingPlanObjective();
        obj1.setId(1L);
        obj1.setSchemeId(30L);
        obj1.setContent("海洋目标");
        TeachingPlanObjective obj2 = new TeachingPlanObjective();
        obj2.setId(2L);
        obj2.setSchemeId(40L);
        obj2.setContent("大气目标");
        TeachingPlanObjective orphanObj = new TeachingPlanObjective();
        orphanObj.setId(3L);
        orphanObj.setSchemeId(247L);
        orphanObj.setContent("历史方案247残留目标");
        TeachingPlanObjective nullObj = new TeachingPlanObjective();
        nullObj.setId(4L);
        nullObj.setSchemeId(null);
        nullObj.setContent("历史空方案目标");
        when(mapper(TeachingPlanObjectiveMapper.class).selectByPlanAndScheme(379L, null, false))
                .thenReturn(List.of(obj1, obj2, orphanObj, nullObj));

        List<CourseTeachingPlanModel.SchemeObjectiveGroup> objGroups = ReflectionTestUtils.invokeMethod(
                service, "buildSchemeObjectiveGroups", 379L, validSchemes, false);
        assertEquals(List.of(30L, 40L), objGroups.stream()
                .map(CourseTeachingPlanModel.SchemeObjectiveGroup::getSchemeId).collect(Collectors.toList()));
        assertEquals(List.of("2026海洋科学类培养方案（2026）", "2026大气科学类培养方案（2026）"), objGroups.stream()
                .map(CourseTeachingPlanModel.SchemeObjectiveGroup::getSchemeTitle).collect(Collectors.toList()));

        // 未引入任何培养方案的任选课仍保留单组 null，过滤非空历史残留 schemeId
        List<CourseTeachingPlanModel.SchemeObjectiveGroup> unquotedGroups = ReflectionTestUtils.invokeMethod(
                service, "buildSchemeObjectiveGroups", 379L, List.of(), false);
        assertEquals(1, unquotedGroups.size());
        assertNull(unquotedGroups.get(0).getSchemeId());
        assertNull(unquotedGroups.get(0).getSchemeTitle());
        assertEquals(1, unquotedGroups.get(0).getObjectives().size());

        // 实验课任务背景与实践训练课目训练目的同样排除历史 schemeId=247
        TeachingPlanTaskBackground bgValid = new TeachingPlanTaskBackground();
        bgValid.setId(11L);
        bgValid.setSchemeId(30L);
        TeachingPlanTaskBackground bgOrphan = new TeachingPlanTaskBackground();
        bgOrphan.setId(12L);
        bgOrphan.setSchemeId(247L);
        when(mapper(TeachingPlanTaskBackgroundMapper.class).selectByPlanAndScheme(379L, null, false))
                .thenReturn(List.of(bgValid, bgOrphan));
        List<CourseTeachingPlanModel.SchemeTaskBackgroundGroup> bgGroups = ReflectionTestUtils.invokeMethod(
                service, "buildSchemeTaskBackgroundGroups", 379L, validSchemes);
        assertEquals(List.of(30L), bgGroups.stream()
                .map(CourseTeachingPlanModel.SchemeTaskBackgroundGroup::getSchemeId).collect(Collectors.toList()));

        TeachingPlanTrainingPurpose pValid = new TeachingPlanTrainingPurpose();
        pValid.setId(21L);
        pValid.setSchemeId(40L);
        TeachingPlanTrainingPurpose pOrphan = new TeachingPlanTrainingPurpose();
        pOrphan.setId(22L);
        pOrphan.setSchemeId(247L);
        when(mapper(TeachingPlanTrainingPurposeMapper.class).selectByPlanAndScheme(379L, null, false))
                .thenReturn(List.of(pValid, pOrphan));
        List<CourseTeachingPlanModel.SchemeTrainingPurposeGroup> pGroups = ReflectionTestUtils.invokeMethod(
                service, "buildSchemeTrainingPurposeGroups", 379L, validSchemes);
        assertEquals(List.of(40L), pGroups.stream()
                .map(CourseTeachingPlanModel.SchemeTrainingPurposeGroup::getSchemeId).collect(Collectors.toList()));
    }

    @Test
    void multiSchemeObjectiveAssessmentExportsPerSchemeTablesAndImportsWithoutBookmarks() throws Exception {
        TeachingPlanModuleService modules = (TeachingPlanModuleService) ReflectionTestUtils.getField(
                service, "teachingPlanModuleService");
        when(modules.isPublicFoundationCourse(1L)).thenReturn(false);
        when(modules.isGeneralSubjectModuleCourse(1L)).thenReturn(false);

        TeachingPlanSchemeVo s1 = new TeachingPlanSchemeVo();
        s1.setSchemeId(30L);
        s1.setSchemeName("2026海洋科学类培养方案");
        s1.setSchemeVersion("2026");
        TeachingPlanSchemeVo s2 = new TeachingPlanSchemeVo();
        s2.setSchemeId(40L);
        s2.setSchemeName("2026大气科学类培养方案");
        s2.setSchemeVersion("2026");
        when(modules.listSchemes(1L)).thenReturn(List.of(s1, s2));

        TeachingPlanObjective obj1 = new TeachingPlanObjective();
        obj1.setId(101L);
        obj1.setSchemeId(30L);
        obj1.setObjectiveTypeName("知识目标");
        obj1.setContent("掌握海洋与大气仪器设备基本操作原理");
        obj1.setWeight(BigDecimal.ONE);
        TeachingPlanObjective obj2 = new TeachingPlanObjective();
        obj2.setId(201L);
        obj2.setSchemeId(40L);
        obj2.setObjectiveTypeName("知识目标");
        obj2.setContent("掌握海洋与大气仪器设备基本操作原理");
        obj2.setWeight(BigDecimal.ONE);

        CourseTeachingPlanModel.SchemeObjectiveGroup g1 = new CourseTeachingPlanModel.SchemeObjectiveGroup();
        g1.setSchemeId(30L);
        g1.setSchemeTitle("2026海洋科学类培养方案（2026）");
        g1.setObjectives(List.of(obj1));
        CourseTeachingPlanModel.SchemeObjectiveGroup g2 = new CourseTeachingPlanModel.SchemeObjectiveGroup();
        g2.setSchemeId(40L);
        g2.setSchemeTitle("2026大气科学类培养方案（2026）");
        g2.setObjectives(List.of(obj2));
        model.setSchemeObjectiveGroups(List.of(g1, g2));

        TeachingPlanAssessment a1 = new TeachingPlanAssessment();
        a1.setId(501L);
        a1.setAssessmentCategory(2);
        a1.setAssessmentItem("实验操作");
        a1.setWeight(new BigDecimal("0.4"));
        TeachingPlanAssessment a2 = new TeachingPlanAssessment();
        a2.setId(502L);
        a2.setAssessmentCategory(1);
        a2.setAssessmentItem("期末考试");
        a2.setWeight(new BigDecimal("0.6"));
        model.setAssessments(List.of(a1, a2));

        TeachingPlanObjectiveAssessment r1 = new TeachingPlanObjectiveAssessment();
        r1.setObjectiveId(101L);
        r1.setAssessmentId(501L);
        r1.setAssessmentItem("实验操作");
        r1.setWeight(new BigDecimal("0.4"));
        r1.setAssessmentItemContent("海洋实验考核");
        TeachingPlanObjectiveAssessment r2 = new TeachingPlanObjectiveAssessment();
        r2.setObjectiveId(101L);
        r2.setAssessmentId(502L);
        r2.setAssessmentItem("期末考试");
        r2.setWeight(new BigDecimal("0.6"));
        r2.setAssessmentItemContent("海洋期末考核");
        TeachingPlanObjectiveAssessment r3 = new TeachingPlanObjectiveAssessment();
        r3.setObjectiveId(201L);
        r3.setAssessmentId(501L);
        r3.setAssessmentItem("实验操作");
        r3.setWeight(new BigDecimal("0.3"));
        r3.setAssessmentItemContent("大气实验考核");
        TeachingPlanObjectiveAssessment r4 = new TeachingPlanObjectiveAssessment();
        r4.setObjectiveId(201L);
        r4.setAssessmentId(502L);
        r4.setAssessmentItem("期末考试");
        r4.setWeight(new BigDecimal("0.7"));
        r4.setAssessmentItemContent("大气期末考核");
        model.setObjectiveAssessments(List.of(r1, r2, r3, r4));

        // 区分两次插入生成的目标 ID，方便校验落库归属
        java.util.concurrent.atomic.AtomicLong objIdSeq = new java.util.concurrent.atomic.AtomicLong(900L);
        doAnswer(call -> {
            call.<TeachingPlanObjective>getArgument(0).setId(objIdSeq.incrementAndGet());
            return 1;
        }).when(mapper(TeachingPlanObjectiveMapper.class)).insert(any());

        List<XWPFTable> matrixTables = new ArrayList<>();
        TeachingPlanImportResultVo imported = roundTrip(1, 1, doc -> {
            for (XWPFTable t : doc.getTables()) {
                if (t.getNumberOfRows() >= 4
                        && "课程目标".equals(t.getRow(0).getCell(0).getText())
                        && "过程性考核占比".equals(t.getRow(0).getCell(1).getText())) {
                    matrixTables.add(t);
                }
            }
            assertEquals(2, matrixTables.size(), "多方案应按培养方案拆分为两张课程目标达成考核表");
            assertEquals("csys-objective-scheme:30",
                    matrixTables.get(0).getCTTbl().getTblPr().getTblCaption().getVal());
            assertEquals("csys-objective-scheme:40",
                    matrixTables.get(1).getCTTbl().getTblPr().getTblCaption().getVal());
            // 每张表总占比独立统计，不再把两个方案相加成 200%
            assertEquals("40%", matrixTables.get(0).getRow(3).getCell(1).getText());
            assertEquals("60%", matrixTables.get(0).getRow(3).getCell(2).getText());
            assertEquals("100%", matrixTables.get(0).getRow(3).getCell(3).getText());
            assertEquals("30%", matrixTables.get(1).getRow(3).getCell(1).getText());
            assertEquals("70%", matrixTables.get(1).getRow(3).getCell(2).getText());
            assertEquals("100%", matrixTables.get(1).getRow(3).getCell(3).getText());

            // 模拟 Word/WPS 编辑清除文档书签：在目标文案完全相同时仍能按方案分表精确回填
            for (XWPFTable t : doc.getTables()) {
                for (var row : t.getRows()) {
                    for (var cell : row.getTableCells()) {
                        for (var p : cell.getParagraphs()) {
                            while (p.getCTP().sizeOfBookmarkStartArray() > 0) {
                                p.getCTP().removeBookmarkStart(0);
                            }
                            while (p.getCTP().sizeOfBookmarkEndArray() > 0) {
                                p.getCTP().removeBookmarkEnd(0);
                            }
                        }
                    }
                }
            }
        });

        assertTrue(imported.getIssues().isEmpty(), "无书签多方案回导不应产生错误或告警，实际: " + imported.getIssues());
        verify(mapper(TeachingPlanObjectiveAssessmentMapper.class)).insertBatch(argThat(list ->
                list.size() == 4
                        && list.stream().anyMatch(oa -> Long.valueOf(30L).equals(oa.getSchemeId())
                                && Long.valueOf(901L).equals(oa.getObjectiveId())
                                && "实验操作".equals(oa.getAssessmentItem())
                                && new BigDecimal("0.40").compareTo(oa.getWeight()) == 0)
                        && list.stream().anyMatch(oa -> Long.valueOf(40L).equals(oa.getSchemeId())
                                && Long.valueOf(902L).equals(oa.getObjectiveId())
                                && "期末考试".equals(oa.getAssessmentItem())
                                && new BigDecimal("0.70").compareTo(oa.getWeight()) == 0)));
    }

    @Test
    void reverseDictMultiRecognizesCompoundLabelsAndExpandedSubTokens() {
        TeachingPlanWordImporter importer = new TeachingPlanWordImporter();
        TeachingPlanWordImporter.ParseContext ctx = new TeachingPlanWordImporter.ParseContext();
        TeachingPlanWordImporter.putDict(ctx.dictLabelToValue, "sys_plan_teaching_method",
                "讲授式、研讨式、翻转课堂等理论教学方法", "1");
        TeachingPlanWordImporter.putDict(ctx.dictLabelToValue, "sys_plan_teaching_method",
                "实装实弹实操、模拟仿真、实验设计、现地教学、综合演练等实践教学方法", "2");
        TeachingPlanWordImporter.putDict(ctx.dictLabelToValue, "sys_plan_teaching_method",
                "线上线下、慕课、雨课堂等教育信息化手段等", "3");

        TeachingPlanWordImporter.ParseResult r1 = new TeachingPlanWordImporter.ParseResult();
        String full = ReflectionTestUtils.invokeMethod(importer, "reverseDictMulti",
                "讲授式、研讨式、翻转课堂等理论教学方法", "sys_plan_teaching_method", ctx, r1, "六、达成设计");
        assertEquals("1", full);
        assertTrue(r1.issues.isEmpty(), "完整复合字典标签不应触发未匹配告警: " + r1.issues);

        TeachingPlanWordImporter.ParseResult r2 = new TeachingPlanWordImporter.ParseResult();
        String expanded = ReflectionTestUtils.invokeMethod(importer, "reverseDictMulti",
                "讲授式、研讨式、翻转课堂、雨课堂", "sys_plan_teaching_method", ctx, r2, "六、达成设计");
        assertEquals("讲授式、研讨式、翻转课堂、雨课堂", expanded);
        assertTrue(r2.issues.isEmpty(), "前端拆分后的合法字典子项及末项去等前缀不应触发未匹配告警: " + r2.issues);

        TeachingPlanWordImporter.ParseResult r3 = new TeachingPlanWordImporter.ParseResult();
        String unknown = ReflectionTestUtils.invokeMethod(importer, "reverseDictMulti",
                "讲授式、未知自创教法", "sys_plan_teaching_method", ctx, r3, "六、达成设计");
        assertEquals("讲授式、未知自创教法", unknown);
        assertEquals(1, r3.issues.size());
        assertEquals("WARN", r3.issues.get(0).getSeverity());
        assertEquals("未知自创教法", r3.issues.get(0).getRowHint());
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveGraduationBindingsMatchesMultiLineNamesWithCrLfAndCommas() {
        StandardGraduation g1 = new StandardGraduation();
        g1.setId(11L);
        g1.setName("(2) 气象技术与工程专业\r\n①需掌握地面气象观测、高空气象探测、气象雷达探测的基本原理。");
        StandardGraduation g2 = new StandardGraduation();
        g2.setId(12L);
        g2.setName("(2) 气象技术与工程专业\r\n②需掌握气象传感器、信号处理、数据采集的基本原理。");

        TeachingPlanModuleService modules = (TeachingPlanModuleService) ReflectionTestUtils.getField(
                service, "teachingPlanModuleService");
        when(modules.listCourseGraduationByScheme(1L, 40L)).thenReturn(List.of(g1, g2));

        Map<String, List<StandardGraduation>> nameMap = ReflectionTestUtils.invokeMethod(
                service, "buildGraduationNameMap", 1L, 40L);
        List<TeachingPlanImportIssueVo> issues = new ArrayList<>();
        // 模拟 Word 解析后 \r\n 变为 \n 且多条毕业要求以顿号拼接
        String wordCell = "(2) 气象技术与工程专业\n①需掌握地面气象观测、高空气象探测、气象雷达探测的基本原理。、"
                + "(2) 气象技术与工程专业\n②需掌握气象传感器、信号处理、数据采集的基本原理。";
        List<StandardGraduation> matched = ReflectionTestUtils.invokeMethod(
                service, "resolveGraduationBindings", wordCell, "四、课程目标", "目标1", nameMap, issues);

        assertEquals(List.of(11L, 12L), matched.stream().map(StandardGraduation::getId).collect(Collectors.toList()));
        assertTrue(issues.isEmpty(), "含换行和顿号的多条毕业要求应完整匹配且无告警: " + issues);
    }

    @Test
    @SuppressWarnings("unchecked")
    void unquotedElectiveCourseExportsAndImportsNullSchemeTargetDesigns() throws Exception {
        ((Map<String, String>) ReflectionTestUtils.getField(service, "courseModuleDictionaryIdToNameMap"))
                .put("test", "Test");
        TeachingPlanModuleService modules = (TeachingPlanModuleService) ReflectionTestUtils.getField(
                service, "teachingPlanModuleService");
        when(modules.isPublicFoundationCourse(1L)).thenReturn(false);
        when(modules.isGeneralSubjectModuleCourse(1L)).thenReturn(false);
        when(modules.listSchemes(1L)).thenReturn(List.of());
        course.setId(1L);
        course.setName("海洋科普任选");
        course.setType("1");
        course.setCourseAttr("3");

        CourseKnowledgePointVo kp = new CourseKnowledgePointVo();
        kp.setId(12L);
        kp.setName("海洋概观");
        CourseKnowledgeUnitVo ku = new CourseKnowledgeUnitVo();
        ku.setId(11L);
        ku.setName("绪论");
        ku.setKnowledgePoints(List.of(kp));
        IKnowledgeUnitService knowledge = (IKnowledgeUnitService) ReflectionTestUtils.getField(
                service, "knowledgeUnitService");
        when(knowledge.listByCourseId(1L)).thenReturn(List.of(ku));

        TeachingPlanTargetDesign validNullScheme = new TeachingPlanTargetDesign();
        validNullScheme.setId(301L);
        validNullScheme.setSchemeId(null);
        validNullScheme.setDesignTypeCode("1");
        validNullScheme.setDesignTypeName("知识目标");
        validNullScheme.setKnowledgeUnitId(11L);
        validNullScheme.setKnowledgeUnitName("绪论");
        validNullScheme.setKnowledgePointId(12L);
        validNullScheme.setKnowledgePointName("海洋概观");
        validNullScheme.setObjectiveText("了解海洋基本常识");
        validNullScheme.setContentText("绪论");
        validNullScheme.setHours(new BigDecimal("2"));

        TeachingPlanTargetDesign orphanSchemeDesign = new TeachingPlanTargetDesign();
        orphanSchemeDesign.setId(302L);
        orphanSchemeDesign.setSchemeId(247L);
        orphanSchemeDesign.setDesignTypeCode("1");
        orphanSchemeDesign.setDesignTypeName("知识目标");
        orphanSchemeDesign.setObjectiveText("历史残留方案目标");

        when(modules.listTargetDesign(70L, null, null)).thenReturn(List.of(validNullScheme, orphanSchemeDesign));
        TeachingPlan plan = new TeachingPlan();
        plan.setId(70L);
        plan.setSourceCourseId(1L);
        plan.setPlanType(1);
        com.doinner.csys.domain.vo.TeachingPlanDetailVo detail = new com.doinner.csys.domain.vo.TeachingPlanDetailVo();
        detail.setPublicFoundation(false);
        detail.setCourseAttr("任选");

        CourseTeachingPlanModel built = ReflectionTestUtils.invokeMethod(
                service, "buildModel", course, plan, detail, 70L, List.of());
        assertEquals(1, built.getTargetDesigns().size(), "未挂方案任选课应保留 scheme_id=null 的设计并过滤历史残留方案");
        assertEquals("了解海洋基本常识", built.getTargetDesigns().get(0).getObjectiveText());

        // 同步验证未挂方案任选课的 Word 导入闭环（04目标 + 06达成设计 + 08.2考核设计）
        validNullScheme.setDesignTypeName("知识目标");
        TeachingPlanObjective obj = new TeachingPlanObjective();
        obj.setId(401L);
        obj.setSchemeId(null);
        obj.setObjectiveTypeName("知识目标");
        obj.setContent("了解海洋基本常识");
        obj.setWeight(BigDecimal.ONE);
        CourseTeachingPlanModel.SchemeObjectiveGroup g = new CourseTeachingPlanModel.SchemeObjectiveGroup();
        g.setSchemeId(null);
        g.setObjectives(List.of(obj));
        model.setSchemeObjectiveGroups(List.of(g));
        model.setKnowledgeUnits(List.of(ku));
        model.setTargetDesigns(List.of(validNullScheme));
        TeachingPlanAssessment exam = new TeachingPlanAssessment();
        exam.setId(501L);
        exam.setAssessmentCategory(1);
        exam.setAssessmentItem("期末考查");
        exam.setWeight(BigDecimal.ONE);
        model.setAssessments(List.of(exam));
        TeachingPlanObjectiveAssessment oa = new TeachingPlanObjectiveAssessment();
        oa.setObjectiveId(401L);
        oa.setAssessmentId(501L);
        oa.setAssessmentItem("期末考查");
        oa.setWeight(BigDecimal.ONE);
        model.setObjectiveAssessments(List.of(oa));

        TeachingPlanImportResultVo imported = roundTrip(1, 1, doc -> {
            XWPFTable knowledgeTable = table(doc, "知识单元");
            assertEquals("了解海洋基本常识", knowledgeTable.getRow(1).getCell(2).getText());
            assertEquals("绪论", knowledgeTable.getRow(1).getCell(3).getText());
        });
        assertTrue(imported.getIssues().isEmpty(), "未挂方案任选课回导不应产生错误或告警，实际: "
                + imported.getIssues().stream().map(i -> i.getSeverity() + ":" + i.getField() + ":" + i.getMessage())
                        .collect(Collectors.joining("; ")));
        verify(mapper(TeachingPlanObjectiveMapper.class)).insert(argThat(o ->
                o.getSchemeId() == null && "了解海洋基本常识".equals(o.getContent())));
        verify(mapper(TeachingPlanTargetDesignMapper.class)).insert(argThat(d ->
                d.getSchemeId() == null && "了解海洋基本常识".equals(d.getObjectiveText())
                        && "绪论".equals(d.getContentText())));
    }

    @Test
    void mergedKnowledgePointsSplitAndBindToCourseKnowledgeTree() throws Exception {
        CourseKnowledgePointVo p1 = new CourseKnowledgePointVo();
        p1.setId(101L);
        p1.setName("海洋概观");
        CourseKnowledgePointVo p2 = new CourseKnowledgePointVo();
        p2.setId(102L);
        p2.setName("海洋科学");
        CourseKnowledgePointVo p3 = new CourseKnowledgePointVo();
        p3.setId(103L);
        p3.setName("人类与海洋");
        CourseKnowledgeUnitVo u1 = new CourseKnowledgeUnitVo();
        u1.setId(11L);
        u1.setName("绪论");
        u1.setKnowledgePoints(List.of(p1, p2, p3));

        CourseKnowledgePointVo p4 = new CourseKnowledgePointVo();
        p4.setId(201L);
        p4.setName("海水的温度、盐度与密度");
        CourseKnowledgePointVo p5 = new CourseKnowledgePointVo();
        p5.setId(202L);
        p5.setName("海水热学性质");
        CourseKnowledgeUnitVo u2 = new CourseKnowledgeUnitVo();
        u2.setId(12L);
        u2.setName("海水性质");
        u2.setKnowledgePoints(List.of(p4, p5));

        IKnowledgeUnitService knowledge = (IKnowledgeUnitService) ReflectionTestUtils.getField(
                service, "knowledgeUnitService");
        when(knowledge.listByCourseId(1L)).thenReturn(List.of(u1, u2));

        // 构造一个两行合并知识点的知识目标表：每行把多个知识点写在同一格
        TeachingPlanWordImporter.ParseContext ctx = new TeachingPlanWordImporter.ParseContext();
        ctx.expectedDocType = 1;
        ctx.publicFoundation = true;
        ctx.knowledgeUnits = List.of(u1, u2);

        TeachingPlanWordImporter importer = new TeachingPlanWordImporter();
        TeachingPlanWordImporter.ParseResult r1 = new TeachingPlanWordImporter.ParseResult();
        @SuppressWarnings("unchecked")
        List<TeachingPlanTargetDesign.KnowledgePointItem> split1 = ReflectionTestUtils.invokeMethod(
                importer, "matchKnowledgePoints", "绪论", "认识海洋科学、海洋概观、人类与海洋", ctx, r1);
        assertTrue(r1.issues.isEmpty(), "合并知识点应完整拆配且无告警: " + r1.issues);
        assertEquals(List.of(102L, 101L, 103L), split1.stream()
                .map(TeachingPlanTargetDesign.KnowledgePointItem::getKnowledgePointId).collect(Collectors.toList()));

        // 知识点名称自身含顿号时，优先贪心匹配完整知识点，不误拆
        TeachingPlanWordImporter.ParseResult r2 = new TeachingPlanWordImporter.ParseResult();
        @SuppressWarnings("unchecked")
        List<TeachingPlanTargetDesign.KnowledgePointItem> split2 = ReflectionTestUtils.invokeMethod(
                importer, "matchKnowledgePoints", "海水性质", "海水的温度、盐度与密度、海水热学性质", ctx, r2);
        assertTrue(r2.issues.isEmpty(), "含顿号知识点合并单元格应精确匹配且无告警: " + r2.issues);
        assertEquals(List.of(201L, 202L), split2.stream()
                .map(TeachingPlanTargetDesign.KnowledgePointItem::getKnowledgePointId).collect(Collectors.toList()));

        // 部分匹配时：已匹配的正常绑定，仅对未匹配片段报 WARN
        TeachingPlanWordImporter.ParseResult r3 = new TeachingPlanWordImporter.ParseResult();
        @SuppressWarnings("unchecked")
        List<TeachingPlanTargetDesign.KnowledgePointItem> split3 = ReflectionTestUtils.invokeMethod(
                importer, "matchKnowledgePoints", "绪论", "海洋概观、未知扩展点", ctx, r3);
        assertEquals(1, r3.issues.size());
        assertEquals("WARN", r3.issues.get(0).getSeverity());
        assertTrue(r3.issues.get(0).getMessage().contains("未知扩展点"));
        assertTrue(split3.stream().anyMatch(it -> Long.valueOf(101L).equals(it.getKnowledgePointId())));

        // 端到端验证：把导出表首行知识点改成合并写法后导入，整条设计绑定全部3个知识点且共享目标/学时
        model.setKnowledgeUnits(List.of(u1));
        TeachingPlanTargetDesign d = new TeachingPlanTargetDesign();
        d.setDesignTypeName("知识目标");
        d.setKnowledgeUnitId(11L);
        d.setKnowledgePointId(101L);
        d.setObjectiveText("了解海洋科学定义与特点");
        d.setContentText("绪论");
        d.setHours(new BigDecimal("4"));
        model.setTargetDesigns(List.of(d));
        TeachingPlanImportResultVo imported = roundTrip(1, 1, doc -> {
            XWPFTable kt = table(doc, "知识单元");
            edit(kt, 1, 1, "认识海洋科学、海洋概观、人类与海洋");
        });
        assertTrue(imported.getIssues().isEmpty(), "合并知识点端到端回导应无告警: " + imported.getIssues());
        verify(mapper(TeachingPlanTargetDesignMapper.class)).insert(argThat(saved ->
                "了解海洋科学定义与特点".equals(saved.getObjectiveText())
                        && new BigDecimal("4").compareTo(saved.getHours()) == 0
                        && saved.getKnowledgePoints() != null
                        && saved.getKnowledgePoints().size() == 3
                        && saved.getKnowledgePoints().stream()
                                .map(TeachingPlanTargetDesign.KnowledgePointItem::getKnowledgePointId)
                                .collect(Collectors.toSet()).equals(java.util.Set.of(101L, 102L, 103L))));
    }
}

