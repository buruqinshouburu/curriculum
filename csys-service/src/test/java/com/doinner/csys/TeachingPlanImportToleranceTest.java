package com.doinner.csys;

import com.doinner.common.core.utils.SpringUtils;
import com.doinner.common.redis.service.RedisService;
import com.doinner.csys.controller.TeachingPlanController;
import com.doinner.csys.dao.CourseMapper;
import com.doinner.csys.dao.TeachingPlanMapper;
import com.doinner.csys.dao.TeachingPlanPracticeItemDetailMapper;
import com.doinner.csys.domain.TeachingPlan;
import com.doinner.csys.domain.vo.CourseVo;
import com.doinner.csys.domain.vo.TeachingPlanSchemeVo;
import com.doinner.csys.domain.vo.TeachingPlanImportPreviewVo;
import com.doinner.csys.domain.vo.TeachingPlanImportResultVo;
import com.doinner.csys.entity.csys.CourseTeachingPlanGenerator;
import com.doinner.csys.entity.csys.TeachingPlanWordImporter;
import com.doinner.csys.entity.csys.TeachingPlanWordImporter.ParseContext;
import com.doinner.csys.entity.csys.TeachingPlanWordImporter.ParseResult;
import com.doinner.csys.entity.csys.model.CourseTeachingPlanModel;
import com.doinner.csys.permission.CoursePermissionService;
import com.doinner.csys.service.IKnowledgeUnitService;
import com.doinner.csys.service.TeachingPlanModuleService;
import com.doinner.csys.service.impl.TeachingPlanServiceImpl;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TeachingPlanImportToleranceTest {
    private static void table(XWPFDocument doc, String... lines) {
        XWPFTable table = doc.createTable(lines.length, lines[0].split("\\|", -1).length);
        for (int i = 0; i < lines.length; i++) {
            String[] values = lines[i].split("\\|", -1);
            for (int j = 0; j < values.length; j++) table.getRow(i).getCell(j).setText(values[j]);
        }
    }

    private static byte[] bytes(XWPFDocument doc) throws Exception {
        try (XWPFDocument source = doc; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            source.write(output);
            return output.toByteArray();
        }
    }

    private static XWPFDocument document(String title) {
        XWPFDocument doc = new XWPFDocument();
        doc.createParagraph().createRun().setText(title);
        return doc;
    }

    private static ParseResult parse(XWPFDocument doc, int type) throws Exception {
        ParseContext ctx = new ParseContext();
        ctx.expectedDocType = type;
        ctx.publicFoundation = true;
        ctx.replacingPlan = true;
        return new TeachingPlanWordImporter().parse(new ByteArrayInputStream(bytes(doc)), ctx);
    }

    @Test
    void coverRepeatedHeadersAndReorderedColumnsDoNotChangeData() throws Exception {
        XWPFDocument doc = document("2026 年度");
        table(doc, "封面|单位", "填报人|张老师");
        doc.createParagraph().createRun().setText("《系统设计》课 程　教学计划（修订版）");
        table(doc, "|||", "职 称|教　师姓名|备注|授课内容", "教授|李 明|无|A  B",
                "职称|教师姓名|备注|授课内容", "讲师|刘华||二");
        table(doc, "学 时安排|教学内容|专题名称", "２．５ 学时|Unit A|第一专题", "2|Unit B|第二专题",
                "4.5||合计");
        table(doc, "教材名称|作者|出版社", "讲义|张三|教学出版社");
        ParseResult result = parse(doc, 1);
        assertTrue(result.issues.isEmpty());
        assertEquals(2, result.teachers.size());
        assertEquals("李 明", result.teachers.get(0).getTeacherName());
        assertEquals("A  B", result.teachers.get(0).getLectureContent());
        assertEquals("", result.teachers.get(0).getDuty());
        assertEquals(2, result.contents.size());
        assertEquals(new BigDecimal("2.5"), result.contents.get(0).getHours());
        assertEquals("Unit A", result.contents.get(0).getContent());
        assertEquals("教学出版社", result.textbooks.get(0).getPublisher());
    }

    @Test
    void weightSupportsFullWidthAndSmallPercentages() throws Exception {
        XWPFDocument doc = document("实验课程教学计划");
        table(doc, "实验项目名称|考核方式|成绩评定|权重|评价标准",
                "甲|答辩||３０％|标准一", "乙|笔试||1%|标准二", "丙|报告||0.5%|标准三",
                "丁|报告||0.685|标准四", "合计|||100%|");
        ParseResult result = parse(doc, 3);
        assertTrue(result.issues.isEmpty());
        assertEquals(4, result.assessments.size());
        String[] values = {"0.3", "0.01", "0.005", "0.685"};
        for (int i = 0; i < values.length; i++) {
            assertEquals(0, new BigDecimal(values[i]).compareTo(result.assessments.get(i).getWeight()));
        }
    }

    @Test
    void numberedTemplateDoesNotRequireMatchingChapterAndUnitNames() throws Exception {
        XWPFDocument doc = document("课程教学计划");
        table(doc, "专题|内容|学时安排", "第一专题|绪论|2");
        table(doc, "序号|知识单元|知识点|支撑的课程知识目标|教学内容|教学环节|教法|学法|学时",
                "1|海洋概论|海洋与人类|了解海洋|自定义教学内容||||2");
        ParseResult result = parse(doc, 1);
        assertTrue(result.issues.stream().noneMatch(i -> "ERROR".equals(i.getSeverity())));
        assertTrue(result.issues.stream().anyMatch(i -> "knowledgeUnit".equals(i.getField())));
        assertEquals("海洋概论", result.targetDesigns.get(0).getKnowledgeUnitName());
        assertEquals("自定义教学内容", result.targetDesigns.get(0).getContentText());
        assertNull(result.targetDesigns.get(0).getKnowledgeUnitId());
    }

    @Test
    void oldAndNewCategoryNamesAreEquivalent() throws Exception {
        for (String label : List.of("过程性考核", "形成性考核", "形　成 性考核：")) {
            XWPFDocument doc = document("课程教学计划");
            table(doc, "考核项目||考核方式|评定机制|权重|评价标准",
                    "终结性考核|期末考试|||50%|", label + "|作业|||30%|", "|测试|||20%|");
            ParseResult result = parse(doc, 1);
            assertTrue(result.issues.isEmpty());
            assertEquals(1, result.assessments.get(0).getAssessmentCategory());
            assertEquals(2, result.assessments.get(1).getAssessmentCategory());
            assertEquals(2, result.assessments.get(2).getAssessmentCategory());
        }
    }

    @Test
    void unknownCategoryCannotLeakAcrossGroups() throws Exception {
        XWPFDocument doc = document("课程教学计划");
        table(doc, "考核类别|考核项目|考核方式|评定机制|权重|评价标准",
                "总结性考核|期末考试|||50%|", "过程性|作业|||20%|", "|测试|||10%|", "其他类型|实践|||20%|");
        ParseResult result = parse(doc, 1);
        assertEquals(1, result.assessments.get(0).getAssessmentCategory());
        assertEquals(2, result.assessments.get(1).getAssessmentCategory());
        assertEquals(2, result.assessments.get(2).getAssessmentCategory());
        assertTrue(result.issues.stream().anyMatch(i -> "assessmentCategory".equals(i.getField())
                && "ERROR".equals(i.getSeverity()) && "第5行".equals(i.getRowHint())));
    }

    @Test
    void assessmentColumnsCanMoveWithoutLosingScoreRule() throws Exception {
        XWPFDocument doc = document("实践训练课目教学计划");
        table(doc, "序号|评价标准|考核项目|权重|考核方式|评定机制",
                "1|达标|展示|30%|答辩|百分制", "计分规则|加权平均||||");
        ParseResult result = parse(doc, 2);
        assertTrue(result.issues.isEmpty());
        assertEquals("展示", result.assessments.get(0).getAssessmentItem());
        assertEquals("达标", result.assessments.get(0).getStandard());
        assertEquals("答辩", result.assessments.get(0).getMethod());
        assertEquals("加权平均", result.scoreRule);
    }

    @Test
    void arrangementRecognizesThirdHeaderRowAndSpaceInStepLabel() throws Exception {
        XWPFDocument doc = document("实践项目教学计划");
        table(doc, "团队组织与管理|团队规模|5人", "|分工方式|分组", "项目实施|项目 步骤|有关要求", "|验收|提交报告");
        ParseResult result = parse(doc, 4);
        assertTrue(result.issues.isEmpty());
        assertEquals(2, result.sections.size());
        assertEquals("验收", result.processSteps.get(0).getStepName());
        assertEquals("提交报告", result.processSteps.get(0).getRequirement());
    }

    @Test
    void reorderedObjectivesHandleEmptyLeadingRowAndTemplateAlias() throws Exception {
        XWPFDocument doc = document("课程教学计划");
        table(doc, "||", "目标内容|支撑的毕业要求观测点|目标 类型", "理解定义|要求 1|知识目标");
        ParseResult result = parse(doc, 1);
        assertTrue(result.issues.isEmpty());
        assertEquals("理解定义", result.objectives.get(0).objective.getContent());
        assertEquals("要求 1", result.objectives.get(0).graduationRaw);
    }

    @Test
    void errorsPointToPhysicalRowsAndDoNotConcatenateDigits() throws Exception {
        XWPFDocument doc = document("课程教学计划");
        table(doc, "||", "专题|内容|学时", "专题一|正文|理论2，实践4");
        table(doc, "教员姓名|职称|教师姓名", "张三|讲师|李四");
        table(doc, "考核项目|考核方式|评定机制|权重|评价标准", "作业|考查||120%|");
        ParseResult result = parse(doc, 1);
        assertNull(result.contents.get(0).getHours());
        assertTrue(result.teachers.isEmpty());
        assertEquals("第3行", result.issues.get(0).getRowHint());
        assertEquals("header", result.issues.get(1).getField());
        assertEquals("weight", result.issues.get(2).getField());
        assertTrue(result.issues.stream().allMatch(i -> "ERROR".equals(i.getSeverity())));
    }

    @Test
    void schemeMarkersCannotOverrideCourseMembershipOrContradictTheHeading() throws Exception {
        TeachingPlanSchemeVo scheme = new TeachingPlanSchemeVo();
        scheme.setSchemeId(7L);
        scheme.setSchemeName("方案甲");
        ParseContext ctx = new ParseContext();
        ctx.schemes = List.of(scheme);
        for (String caption : List.of("csys-objective-scheme:7", "csys-objective-scheme:8")) {
            XWPFDocument doc = document("实践训练课目教学计划");
            doc.createParagraph().createRun().setText("二、训练目的与支撑毕业要求");
            if (caption.endsWith("7")) doc.createParagraph().createRun().setText("方案乙");
            table(doc, "训练目的|支撑毕业要求", "分析数据|要求1");
            doc.getTables().get(0).getCTTbl().getTblPr().addNewTblCaption().setVal(caption);
            ParseResult parsed = new TeachingPlanWordImporter().parse(new ByteArrayInputStream(bytes(doc)), ctx);
            assertEquals("schemeId", parsed.issues.get(0).getField());
            assertEquals("ERROR", parsed.issues.get(0).getSeverity());
            assertTrue(parsed.trainingPurposes.isEmpty());
        }
    }

    @Test
    void mixedPlansAndUnrelatedDocumentsAreRejected() throws Exception {
        XWPFDocument doc = document("课程教学计划");
        table(doc, "专题|内容|学时", "第一专题|正文|2");
        doc.createParagraph().createRun().setText("《B》实践项目教学计划");
        ParseResult result = parse(doc, 1);
        assertEquals("docType", result.issues.get(0).getField());
        assertFalse(result.hasModuleData());
        assertThrows(IllegalArgumentException.class, () -> parse(document("教学工作总结"), 1));
    }

    @Test
    void emptyGeneratedTemplatesDoNotCountAsModuleData() throws Exception {
        for (int i = 1; i <= 4; i++) {
            CourseTeachingPlanModel model = new CourseTeachingPlanModel();
            model.setDocType(i);
            model.setCourseName("空模板");
            ParseContext ctx = new ParseContext();
            ctx.replacingPlan = true;
            try (InputStream in = new CourseTeachingPlanGenerator().generate(model)) {
                ParseResult result = new TeachingPlanWordImporter().parse(in, ctx);
                assertTrue(result.issues.isEmpty());
                assertFalse(result.hasModuleData());
            }
        }
    }

    @Test
    void serviceRejectsEmptyAndPartlyUnrecognizedDocumentsBeforeDeletingOldPlan() throws Exception {
        TeachingPlanServiceImpl service = new TeachingPlanServiceImpl();
        CourseMapper courses = mock(CourseMapper.class);
        TeachingPlanMapper plans = mock(TeachingPlanMapper.class);
        TeachingPlanPracticeItemDetailMapper details = mock(TeachingPlanPracticeItemDetailMapper.class);
        TeachingPlan plan = new TeachingPlan();
        plan.setId(42L);
        when(plans.selectBySourceCourseIdAndPlanType(1L, 1)).thenReturn(plan);
        when(courses.selectCourseById(1L)).thenReturn(new CourseVo());
        ReflectionTestUtils.setField(service, "courseMapper", courses);
        ReflectionTestUtils.setField(service, "teachingPlanMapper", plans);
        ReflectionTestUtils.setField(service, "teachingPlanPracticeItemDetailMapper", details);
        ReflectionTestUtils.setField(service, "coursePermissions", mock(CoursePermissionService.class));
        ReflectionTestUtils.setField(service, "knowledgeUnitService", mock(IKnowledgeUnitService.class));
        ReflectionTestUtils.setField(service, "teachingPlanModuleService", mock(TeachingPlanModuleService.class));
        ConfigurableListableBeanFactory beans = mock(ConfigurableListableBeanFactory.class);
        when(beans.getBean(RedisService.class)).thenReturn(mock(RedisService.class));
        Object previous = ReflectionTestUtils.getField(SpringUtils.class, "beanFactory");
        try {
            ReflectionTestUtils.setField(SpringUtils.class, "beanFactory", beans);
            TeachingPlanController controller = new TeachingPlanController();
            ReflectionTestUtils.setField(controller, "teachingPlanService", service);
            XWPFDocument valid = document("课程教学计划");
            table(valid, "专题|内容|学时", "专题1|介绍|2");
            MockMvcBuilders.standaloneSetup(controller).build()
                    .perform(multipart("/teachingPlan/importWord/preview")
                            .file(new MockMultipartFile("file", "plan.docx", "application/octet-stream", bytes(valid)))
                            .param("courseId", "1").param("planType", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.canImport").value(true))
                    .andExpect(jsonPath("$.data.existingPlanId").value(42))
                    .andExpect(jsonPath("$.data.recognizedCounts.content").value(1))
                    .andExpect(jsonPath("$.data.issues[0].field").value("overwrite"));
            XWPFDocument previewDoc = document("课程教学计划");
            table(previewDoc, "专题|内容|学时", "专题1|介绍|2");
            TeachingPlanImportPreviewVo preview = service.previewImportWord(1L, 1,
                    new MockMultipartFile("file", "plan.docx", "application/octet-stream", bytes(previewDoc)));
            assertTrue(preview.isCanImport());
            assertEquals(42L, preview.getExistingPlanId());
            assertEquals(1, preview.getRecognizedCounts().get("content"));
            assertEquals(0, preview.getRecognizedCounts().get("teacher"));
            assertEquals("overwrite", preview.getIssues().get(0).getField());

            for (String field : new String[]{"emptyPlan", "table"}) {
                XWPFDocument doc = document("课程教学计划");
                table(doc, "课程名称|课程 A", "课程英文名称|Course A");
                if ("table".equals(field)) {
                    table(doc, "专题|内容|学时", "专题1|介绍|2");
                    table(doc, "未知列一|未知列二", "A|B");
                }
                MockMultipartFile file = new MockMultipartFile("file", "plan.docx", "application/octet-stream", bytes(doc));
                TeachingPlanImportPreviewVo rejected = service.previewImportWord(1L, 1, file);
                assertFalse(rejected.isCanImport());
                assertEquals(field, rejected.getIssues().get(0).getField());
                TeachingPlanImportResultVo result = service.importWord(1L, 1, file);
                assertEquals(42L, result.getPlanId());
                assertEquals(field, result.getIssues().get(0).getField());
                assertEquals("ERROR", result.getIssues().get(0).getSeverity());
                assertTrue(result.getSuccessCounts().isEmpty());
            }
            verifyNoInteractions(details);
            verify(plans, never()).updateById(any());
            verify(plans, never()).insert(any());
        } finally {
            ReflectionTestUtils.setField(SpringUtils.class, "beanFactory", previous);
        }
    }
}
