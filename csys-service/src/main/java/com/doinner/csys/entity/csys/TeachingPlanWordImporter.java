package com.doinner.csys.entity.csys;

import com.doinner.csys.domain.TeachingPlanAssessment;
import com.doinner.csys.domain.TeachingPlanCondition;
import com.doinner.csys.domain.TeachingPlanContent;
import com.doinner.csys.domain.TeachingPlanObjective;
import com.doinner.csys.domain.TeachingPlanPracticeItem;
import com.doinner.csys.domain.TeachingPlanPracticeItemDetail;
import com.doinner.csys.domain.TeachingPlanProcessStep;
import com.doinner.csys.domain.TeachingPlanSection;
import com.doinner.csys.domain.TeachingPlanTargetDesign;
import com.doinner.csys.domain.TeachingPlanTaskBackground;
import com.doinner.csys.domain.TeachingPlanTeacher;
import com.doinner.csys.domain.TeachingPlanTextbook;
import com.doinner.csys.domain.TeachingPlanTrainingPurpose;
import com.doinner.csys.domain.vo.TeachingPlanImportIssueVo;
import com.doinner.csys.domain.vo.TeachingPlanSchemeVo;
import com.doinner.csys.domain.vo.CourseKnowledgePointVo;
import com.doinner.csys.domain.vo.CourseKnowledgeUnitVo;
import com.doinner.csys.utils.AssessmentCriteriaCodec;
import org.apache.commons.lang3.StringUtils;
import org.apache.poi.xwpf.usermodel.BodyElementType;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;

import java.io.InputStream;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.doinner.csys.entity.csys.TeachingPlanImportTable.key;

/**
 * 教学计划 Word 解析器（与 {@link CourseTeachingPlanGenerator} 版式对称）。
 * 只做解析，不落库；匹配失败写入 issues，调用方决定跳过策略。
 */
public class TeachingPlanWordImporter {
    static final String SCHEME_PREFIX = "csys-objective-scheme:";
    static final String DESIGN_SCHEME_PREFIX = "CsysD_";

    public static final int DOC_TYPE_COURSE = CourseTeachingPlanGenerator.DOC_TYPE_COURSE;
    public static final int DOC_TYPE_PRACTICE_SUBJECT = CourseTeachingPlanGenerator.DOC_TYPE_PRACTICE_SUBJECT;
    public static final int DOC_TYPE_EXPERIMENT_COURSE = CourseTeachingPlanGenerator.DOC_TYPE_EXPERIMENT_COURSE;
    public static final int DOC_TYPE_PRACTICE_PROJECT = CourseTeachingPlanGenerator.DOC_TYPE_PRACTICE_PROJECT;

    private static final Pattern H1 = Pattern.compile("^[一二三四五六七八九十]+[、.．].+");
    private static final Pattern H2_PAREN = Pattern.compile("^\\([一二三四五六七八九十]+\\).+");
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)");

    /** 实践明细标签 → detailType */
    private static final Map<String, String> DETAIL_LABEL_TO_CODE = new LinkedHashMap<>();

    static {
        DETAIL_LABEL_TO_CODE.put("目的与任务", "purpose_task");
        DETAIL_LABEL_TO_CODE.put("实验目的与任务", "purpose_task");
        DETAIL_LABEL_TO_CODE.put("训练的能力点", "ability_point");
        DETAIL_LABEL_TO_CODE.put("原理", "principle");
        DETAIL_LABEL_TO_CODE.put("实验原理", "principle");
        DETAIL_LABEL_TO_CODE.put("内容及要求", "content_requirement");
        DETAIL_LABEL_TO_CODE.put("实验内容及要求", "content_requirement");
        DETAIL_LABEL_TO_CODE.put("结果及要求", "result_requirement");
        DETAIL_LABEL_TO_CODE.put("实验结果及要求", "result_requirement");
        DETAIL_LABEL_TO_CODE.put("教学设计", "teaching_design");
        DETAIL_LABEL_TO_CODE.put("拟解决的复杂问题", "complex_problem");
        DETAIL_LABEL_TO_CODE.put("主要任务", "main_task");
        DETAIL_LABEL_TO_CODE.put("总体设计", "overall_design");
        DETAIL_LABEL_TO_CODE.put("成果形式及要求", "outcome_requirement");
    }

    private static final Map<String, String> SECTION_TITLE_TO_CODE = new LinkedHashMap<>();

    static {
        SECTION_TITLE_TO_CODE.put("任务背景", "task_background");
        SECTION_TITLE_TO_CODE.put("任务背景描述", "task_background");
        SECTION_TITLE_TO_CODE.put("技术目标", "tech_target");
        SECTION_TITLE_TO_CODE.put("能力目标", "ability_target");
        SECTION_TITLE_TO_CODE.put("训练任务", "task");
        SECTION_TITLE_TO_CODE.put("总体设计", "overall_design");
        SECTION_TITLE_TO_CODE.put("拟解决的复杂问题", "complex_problem");
        SECTION_TITLE_TO_CODE.put("主要任务", "main_task");
    }

    /** 解析上下文（字典、方案、知识单元） */
    public static class ParseContext {
        public Map<String, String> dictLabelToValue = new HashMap<>();
        public List<TeachingPlanSchemeVo> schemes = new ArrayList<>();
        public boolean publicFoundation;
        /** 允许未挂接培养方案时以 scheme_id = null 导入（如统设课、未引入方案的任选课）。 */
        public boolean allowNullScheme;
        public List<CourseKnowledgeUnitVo> knowledgeUnits = new ArrayList<>();
        /** 课程 type 映射出的期望 docType，与实际类型不一致时拒绝导入 */
        public Integer expectedDocType;
        /** 覆盖已有计划时，未识别的正文表格可能导致旧模块被清空。 */
        public boolean replacingPlan;

        public boolean isNullSchemeMode() {
            return publicFoundation || (allowNullScheme && (schemes == null
                    || schemes.stream().noneMatch(s -> s != null && s.getSchemeId() != null)));
        }
    }

    /** 解析结果 */
    public static class ParseResult {
        public int docType = DOC_TYPE_COURSE;
        private int titleIndex;
        public String courseEnName;
        public String scoreRule;
        public List<TeachingPlanTeacher> teachers = new ArrayList<>();
        public List<TeachingPlanSection> sections = new ArrayList<>();
        public List<TeachingPlanProcessStep> processSteps = new ArrayList<>();
        public List<ParsedObjective> objectives = new ArrayList<>();
        /** type3 实验课程任务背景（可多条，每条含背景描述/技术目标/能力目标 + 支撑毕业要求候选） */
        public List<ParsedTaskBackground> taskBackgrounds = new ArrayList<>();
        /** type2 实践训练课目训练目的（可多条，每条单个训练目的 + 支撑毕业要求候选） */
        public List<ParsedTrainingPurpose> trainingPurposes = new ArrayList<>();
        public List<TeachingPlanContent> contents = new ArrayList<>();
        public List<TeachingPlanTargetDesign> targetDesigns = new ArrayList<>();
        public List<ParsedPracticeItem> practiceItems = new ArrayList<>();
        public List<TeachingPlanAssessment> assessments = new ArrayList<>();
        private final Map<String, TeachingPlanAssessment> assessmentKeys = new HashMap<>();
        public List<TeachingPlanTextbook> textbooks = new ArrayList<>();
        public List<TeachingPlanCondition> conditions = new ArrayList<>();
        /** type4 实践项目第二节「支撑的课程目标或训练目的」单元格原文（落库时匹配候选重建绑定） */
        public String supportObjectiveRaw;
        /** type4 实践项目第二节「涉及的知识体系或训练内容」单元格原文（落库时匹配候选重建绑定） */
        public String supportContentRaw;
        public List<TeachingPlanImportIssueVo> issues = new ArrayList<>();

        /** 与写入结果沿用相同模块名，关联 ID 须在落库阶段才能确定。 */
        public Map<String, Integer> moduleCounts() {
            Map<String, Integer> counts = new LinkedHashMap<>();
            if (docType == DOC_TYPE_COURSE || docType == DOC_TYPE_EXPERIMENT_COURSE) {
                counts.put("teacher", teachers.size());
                counts.put("textbook", textbooks.size());
                counts.put("practiceItem", practiceItems.size());
                counts.put("practiceItemDetail", practiceItems.stream().mapToInt(p -> p.details.size()).sum());
            }
            if (docType == DOC_TYPE_COURSE) {
                counts.put("objective", objectives.size());
                counts.put("objectiveAssessment", objectives.stream().mapToInt(o -> o.assessments.size()).sum());
                counts.put("targetDesign", targetDesigns.size());
            }
            if (docType == DOC_TYPE_PRACTICE_SUBJECT) counts.put("trainingPurpose", trainingPurposes.size());
            if (docType == DOC_TYPE_EXPERIMENT_COURSE) counts.put("taskBackground", taskBackgrounds.size());
            if (docType == DOC_TYPE_COURSE || docType == DOC_TYPE_PRACTICE_SUBJECT) counts.put("content", contents.size());
            if (docType == DOC_TYPE_PRACTICE_PROJECT || docType == DOC_TYPE_PRACTICE_SUBJECT) {
                counts.put("processStep", processSteps.size());
            }
            if (docType != DOC_TYPE_EXPERIMENT_COURSE) {
                counts.put("section", sections.size());
                counts.put("condition", conditions.size());
            }
            counts.put("assessment", assessments.size());
            return counts;
        }

        public boolean hasModuleData() {
            return !teachers.isEmpty() || sections.stream().anyMatch(s -> StringUtils.isNotBlank(s.getContent()))
                    || !processSteps.isEmpty() || !objectives.isEmpty() || !taskBackgrounds.isEmpty()
                    || !trainingPurposes.isEmpty() || !contents.isEmpty() || !targetDesigns.isEmpty()
                    || !practiceItems.isEmpty() || !assessments.isEmpty() || !textbooks.isEmpty()
                    || !conditions.isEmpty() || StringUtils.isNotBlank(supportObjectiveRaw)
                    || StringUtils.isNotBlank(supportContentRaw);
        }
    }

    public static class ParsedObjective {
        private String documentKey;
        public TeachingPlanObjective objective = new TeachingPlanObjective();
        public List<String> graduationNames = new ArrayList<>();
        public List<ParsedObjectiveAssessment> assessments = new ArrayList<>();
        /** 支撑毕业要求单元格原文（落库时优先整串匹配，避免名称含分隔符被拆碎） */
        public String graduationRaw;
        public String schemeTitle;
    }

    /** type3 实验课程任务背景解析行（对标 ParsedObjective）。 */
    public static class ParsedTaskBackground {
        public TeachingPlanTaskBackground taskBackground = new TeachingPlanTaskBackground();
        public List<String> graduationNames = new ArrayList<>();
        /** 支撑毕业要求单元格原文（落库时优先整串匹配） */
        public String graduationRaw;
        public String schemeTitle;
    }

    /** type2 实践训练课目训练目的解析行（对标 ParsedTaskBackground，仅单个训练目的值）。 */
    public static class ParsedTrainingPurpose {
        public TeachingPlanTrainingPurpose purpose = new TeachingPlanTrainingPurpose();
        public List<String> graduationNames = new ArrayList<>();
        /** 支撑毕业要求单元格原文（落库时优先整串匹配） */
        public String graduationRaw;
        public String schemeTitle;
    }

    /** 课程目标达成考核评价设计表中的一项关联，待目标和考核项落库后补齐 ID。 */
    public static class ParsedObjectiveAssessment {
        /** 本次文档内匹配的考核行，只使用导入后新生成的 ID。 */
        public TeachingPlanAssessment assessment;
        public String assessmentItem;
        public BigDecimal weight;
        public String assessmentItemContent;
    }

    public static class ParsedPracticeItem {
        private String documentKey;
        public TeachingPlanPracticeItem item = new TeachingPlanPracticeItem();
        public List<TeachingPlanPracticeItemDetail> details = new ArrayList<>();
    }

    public ParseResult parse(InputStream in, ParseContext ctx) throws Exception {
        if (ctx == null) {
            ctx = new ParseContext();
        }
        ParseResult result = new ParseResult();
        try (XWPFDocument doc = new XWPFDocument(in)) {
            result.docType = detectDocType(doc, result, ctx.expectedDocType);
            if (result.issues.isEmpty()) walk(doc, result, ctx);
        }
        return result;
    }

    // ============================ walk ============================

    private void walk(XWPFDocument doc, ParseResult result, ParseContext ctx) {
        String section = "";
        String subSection = "";
        String pendingSchemeTitle = null;
        // type1 课程概述：H3 累积
        String pendingSectionTitle = null;
        StringBuilder pendingSectionBody = new StringBuilder();

        int tableNumber = 0;
        List<IBodyElement> elements = doc.getBodyElements();
        for (int i = result.titleIndex + 1; i < elements.size(); i++) {
            IBodyElement el = elements.get(i);
            if (el.getElementType() == BodyElementType.PARAGRAPH) {
                XWPFParagraph p = (XWPFParagraph) el;
                String text = norm(p.getText());
                if (StringUtils.isBlank(text)) {
                    continue;
                }
                // 说明段落跳过
                if (!section.contains("课程概述") && (text.startsWith("说明") || text.startsWith("教学环节主要包括")
                        || text.startsWith("教法主要包括") || text.startsWith("学法主要包括"))) {
                    continue;
                }
                if (isH1(text, p)) {
                    flushOverviewSection(result, pendingSectionTitle, pendingSectionBody);
                    pendingSectionTitle = null;
                    pendingSectionBody.setLength(0);
                    section = key(text).replace("支撑的毕业要求", "支撑毕业要求");
                    subSection = "";
                    pendingSchemeTitle = null;
                    continue;
                }
                if (H2_PAREN.matcher(key(text)).matches()) {
                    flushOverviewSection(result, pendingSectionTitle, pendingSectionBody);
                    pendingSectionTitle = null;
                    pendingSectionBody.setLength(0);
                    subSection = key(text);
                    pendingSchemeTitle = null;
                    continue;
                }
                if (isH2(text, p) || isSchemeSubtitle(section, subSection, text, p)) {
                    flushOverviewSection(result, pendingSectionTitle, pendingSectionBody);
                    pendingSectionTitle = null;
                    pendingSectionBody.setLength(0);
                    // 目标/任务背景/训练目的节或第八节（二）课程目标达成考核评价设计下的方案小标题
                    if (section.contains("目标与支撑毕业要求") || section.contains("任务背景")
                            || section.contains("训练目的") || isObjectiveAssessmentSubSection(section, subSection)) {
                        pendingSchemeTitle = text;
                    } else {
                        subSection = key(text);
                    }
                    continue;
                }
                // 生成器用三级标题标出小节，短正文和分行正文也必须保留。
                if (section.contains("课程概述")) {
                    if (isH3(p)) {
                        flushOverviewSection(result, pendingSectionTitle, pendingSectionBody);
                        pendingSectionTitle = text;
                        pendingSectionBody.setLength(0);
                    } else if (pendingSectionTitle != null) {
                        if (pendingSectionBody.length() > 0) {
                            pendingSectionBody.append('\n');
                        }
                        pendingSectionBody.append(text);
                    } else {
                        // 无标题直接正文
                        pendingSectionTitle = "课程概述";
                        pendingSectionBody.append(text);
                    }
                    continue;
                }
            } else if (el.getElementType() == BodyElementType.TABLE) {
                flushOverviewSection(result, pendingSectionTitle, pendingSectionBody);
                pendingSectionTitle = null;
                pendingSectionBody.setLength(0);

                XWPFTable table = (XWPFTable) el;
                TeachingPlanImportTable data = new TeachingPlanImportTable(tableToGrid(table),
                        section + " 第" + (++tableNumber) + "张表", result.issues);
                if (data.rows.isEmpty()) continue;
                dispatchTable(section, subSection, pendingSchemeTitle, table, data, result, ctx);
                // 方案小标题只作用于紧随其后的目标/任务背景/训练目的/课程目标达成考核表
                if (section.contains("目标与支撑毕业要求") || section.contains("任务背景")
                        || section.contains("训练目的") || isObjectiveAssessmentSubSection(section, subSection)) {
                    pendingSchemeTitle = null;
                }
            }
        }
        flushOverviewSection(result, pendingSectionTitle, pendingSectionBody);
    }

    private void flushOverviewSection(ParseResult result, String title, StringBuilder body) {
        if (StringUtils.isBlank(title) && (body == null || body.length() == 0)) {
            return;
        }
        TeachingPlanSection s = new TeachingPlanSection();
        s.setSectionTitle(StringUtils.defaultIfBlank(title, "课程概述"));
        s.setSectionCode(mapSectionCode(s.getSectionTitle(), result.sections.size() + 1));
        s.setContent(body == null ? "" : body.toString().trim());
        s.setSort(result.sections.size() + 1);
        result.sections.add(s);
    }

    private void dispatchTable(String section, String subSection, String schemeTitle,
                               XWPFTable table, TeachingPlanImportTable data, ParseResult result, ParseContext ctx) {
        List<List<String>> grid = data.rows;
        List<String> labels = data.labels;
        String header = String.join("", labels);
        // 避免把「实验项目名称」或「项目名称 | 主要内容」当成基本信息。
        if (labels.contains("课程名称") || labels.contains("课目名称")
                || (labels.contains("项目名称") && !header.contains("主要内容"))) {
            parseBasicInfo(grid, result);
            return;
        }
        if (labels.contains("教员姓名") || labels.contains("主讲内容")
                || (labels.contains("姓名") && labels.contains("职称"))) {
            String name = labels.contains("教员姓名") ? "教员姓名" : "姓名";
            parseTeachers(data.project(name, "序号", name, "职称", "职责", "主讲内容"), result);
            return;
        }
        // 目标与支撑毕业要求
        if (labels.contains("目标类型") && (labels.contains("目标内容") || labels.contains("支撑毕业要求"))) {
            parseObjectives(table, data, schemeTitle, result, ctx);
            return;
        }
        // 课程目标达成考核评价设计：课程目标 | 过程性/终结性考核占比 | 课程目标权重 | 考核评价内容
        if (header.contains("课程目标") && header.contains("课程目标权重")
                && header.contains("考核评价内容")) {
            parseObjectiveAssessmentDesign(table, grid, data.offset, schemeTitle, result, ctx);
            return;
        }
        // 教学内容 type1
        if (labels.contains("专题")) {
            String content = labels.contains("教学内容") ? "教学内容" : "内容";
            parseContentsType1(data.project(content, "专题", content, "学时"), data.offset, result);
            return;
        }
        // 训练内容 type2
        if (labels.contains("模块") && header.contains("目的")) {
            String content = labels.contains("训练内容") ? "训练内容" : "内容";
            String purpose = labels.contains("训练目的") ? "训练目的" : "目的";
            parseContentsType2(data.project(content, "模块", content, purpose, "时间安排"), result, ctx);
            return;
        }
        // 知识达成设计
        if (header.contains("知识单元") && header.contains("知识点")) {
            parseKnowledgeDesign(table, grid, data.offset, result, ctx);
            return;
        }
        // 能力/素质达成设计
        if (header.contains("观测点") && header.contains("教学设计")) {
            String designType = mapDesignTypeCode(
                    header.contains("素质") || (!header.contains("能力") && subSection.contains("素质")) ? "素质目标" : "能力目标", ctx);
            parseAbilityQualityDesign(table, grid, data.offset, designType, result, ctx);
            return;
        }
        // 实践项目 + 明细
        if (header.contains("项目名称") && header.contains("主要内容")) {
            parsePracticeItems(table, data, result);
            return;
        }
        // 实施安排：序号 | 实验项目名称 | 学时 | 分组情况 | 实验性质 | 修读性质 | 备注。
        // “实验项目名称 | 考核方式 | … | 评价标准”是实验课程的考核表，不能误判为实施安排。
        if ((header.contains("实验项目名称") && header.contains("学时"))
                || (header.contains("分组情况") && header.contains("实验性质"))) {
            parseExperimentArrangement(table, data, result);
            return;
        }
        // 考核
        if (labels.contains("考核项目") || labels.contains("成果类型") || labels.contains("评价标准")
                || labels.contains("评价准则")) {
            parseAssessments(table, data, result, ctx);
            return;
        }
        // 教材
        if (labels.contains("教材名称") || labels.contains("教材性质") || labels.contains("ISBN")) {
            parseTextbooks(data.project("教材名称", "教材性质", "教材名称", "第一作者", "版次", "出版单位",
                    "出版时间", "ISBN", "出版方式", "教材密级", "是否为政治理论教材", "教材来源"), result, ctx);
            return;
        }
        // 条件
        if (header.contains("条件类型") && header.contains("有关要求")) {
            parseConditions(data.project("有关要求", "条件类型", "有关要求"), result, ctx);
            return;
        }
        // type3 任务背景表
        if (labels.contains("任务背景")) {
            parseTaskBackgroundTable(table, data.project("任务背景", "任务背景", "技术目标", "能力目标", "支撑毕业要求"),
                    schemeTitle, result, ctx);
            return;
        }
        // type2 训练目的表（训练目的 | 支撑毕业要求）
        if (header.contains("训练目的") && header.contains("支撑毕业要求")) {
            parseTrainingPurposeTable(table, data.project("训练目的", "训练目的", "支撑毕业要求"),
                    schemeTitle, result, ctx);
            return;
        }
        // type2 训练任务/总体设计 标签表
        if (cellEquals(grid, 0, 0, "训练任务") || cellEquals(grid, 0, 0, "总体设计")
                || cellEquals(grid, 0, 0, "拟解决的复杂问题") || cellEquals(grid, 0, 0, "主要任务")) {
            parseLabelContentTable(grid, result);
            return;
        }
        // type2/4 组织实施：实施步骤
        if (parseOrganizationSteps(grid, result, ctx)) return;

        String hint = "表头「" + StringUtils.abbreviate(String.join(" | ", labels), 80) + "」";
        if (ctx.replacingPlan && grid.size() > 1 && labels.size() > 1) {
            result.issues.add(TeachingPlanImportIssueVo.error(data.location, hint, "table",
                    "无法识别此表，未覆盖原计划。请核对列名，或移除无需导入的附表"));
        } else {
            result.issues.add(TeachingPlanImportIssueVo.warn(data.location, hint, "table",
                    "未识别此表，已跳过。请核对列名是否与教学计划模板一致"));
        }
    }

    // ============================ parsers ============================

    private void parseBasicInfo(List<List<String>> grid, ParseResult result) {
        for (List<String> row : grid) {
            for (int c = 0; c < row.size(); c++) {
                String cell = row.get(c);
                if (cell == null) {
                    continue;
                }
                if (key(cell).contains("英文名称") && c + 1 < row.size()) {
                    String v = row.get(c + 1);
                    if (StringUtils.isNotBlank(v) && !v.contains("英文名称")) {
                        result.courseEnName = v.trim();
                    }
                }
            }
            // 标签值同行：["课程英文名称", "xxx", ...]
            if (row.size() >= 2 && (row.get(0).contains("英文名称"))) {
                if (StringUtils.isNotBlank(row.get(1))) {
                    result.courseEnName = row.get(1).trim();
                }
            }
        }
    }

    private void parseTeachers(List<List<String>> grid, ParseResult result) {
        // 序号|教员姓名|职称|职责|主讲内容
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            String name = cell(row, 1);
            if (StringUtils.isBlank(name) || isAllBlank(row)) {
                continue;
            }
            TeachingPlanTeacher t = new TeachingPlanTeacher();
            t.setTeacherName(name);
            t.setProfessionalTitle(cell(row, 2));
            t.setDuty(cell(row, 3));
            t.setLectureContent(cell(row, 4));
            t.setSort(result.teachers.size() + 1);
            result.teachers.add(t);
        }
    }

    private void parseObjectives(XWPFTable table, TeachingPlanImportTable data, String schemeTitle,
                                 ParseResult result, ParseContext ctx) {
        List<List<String>> grid = data.project("目标内容", "目标类型", "目标内容", "支撑毕业要求");
        if (grid.stream().skip(1).noneMatch(row -> StringUtils.isNotBlank(cell(row, 1)))) return;
        Long schemeId = resolveSchemeId(table, "四、课程目标与支撑毕业要求", schemeTitle, result, ctx);
        if (!ctx.isNullSchemeMode() && schemeId == null) return;

        String lastType = "";
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            String type = cell(row, 0);
            if (StringUtils.isBlank(type)) {
                type = lastType;
            } else {
                lastType = type;
            }
            String content = cell(row, 1);
            String refs = cell(row, 2);
            if (StringUtils.isBlank(content)) {
                continue;
            }
            ParsedObjective po = new ParsedObjective();
            po.documentKey = bookmark(table, r + data.offset, data.labels.indexOf("目标内容"), "CsysGoal_");
            po.schemeTitle = schemeTitle;
            po.objective.setSchemeId(schemeId);
            po.objective.setContent(content.trim());
            po.objective.setObjectiveTypeName(type);
            po.objective.setObjectiveTypeCode(mapObjectiveType(type, ctx));
            po.objective.setSourceMode(2);
            po.objective.setSort(result.objectives.size() + 1);
            if (StringUtils.isNotBlank(refs)) {
                po.graduationRaw = refs.trim();
                for (String part : refs.split("[、,，;；]")) {
                    String name = part == null ? "" : part.trim();
                    if (StringUtils.isNotBlank(name) && !po.graduationNames.contains(name)) {
                        po.graduationNames.add(name);
                    }
                }
            }
            result.objectives.add(po);
        }
    }

    private String bookmark(XWPFTable table, int row, int col, String prefix) {
        if (col < 0 || row < 0 || row >= table.getNumberOfRows()) return null;
        XWPFTableCell cell = table.getRow(row).getCell(col);
        if (cell == null) return null;
        return cell.getParagraphs().stream().flatMap(p -> p.getCTP().getBookmarkStartList().stream())
                .map(b -> b.getName()).filter(n -> n != null && n.startsWith(prefix))
                .map(n -> n.substring(prefix.length())).findFirst().orElse(null);
    }

    private void parseObjectiveAssessmentDesign(XWPFTable table, List<List<String>> grid, int offset,
                                                String schemeTitle, ParseResult result, ParseContext ctx) {
        if (grid.size() < 2) {
            return;
        }
        var properties = table.getCTTbl().getTblPr();
        String caption = properties != null && properties.isSetTblCaption() ? properties.getTblCaption().getVal() : null;
        boolean hasSchemeContext = StringUtils.startsWith(caption, SCHEME_PREFIX) || StringUtils.isNotBlank(schemeTitle);
        Long tableSchemeId = null;
        if (hasSchemeContext && !ctx.publicFoundation) {
            tableSchemeId = resolveSchemeId(table, "八、考核评价", schemeTitle, result, ctx);
            if (tableSchemeId == null) {
                return;
            }
        }
        final Long resolvedTableSchemeId = tableSchemeId;
        List<ParsedObjective> candidateObjectives = resolvedTableSchemeId != null
                ? result.objectives.stream()
                        .filter(o -> Objects.equals(resolvedTableSchemeId, o.objective.getSchemeId()))
                        .collect(Collectors.toList())
                : result.objectives;
        List<String> headerRow = grid.get(0);
        List<String> itemRow = grid.size() > 1 ? grid.get(1) : Collections.emptyList();
        int firstDataColumn = 1;
        int columnCount = 0;
        for (List<String> row : grid) {
            columnCount = Math.max(columnCount, row == null ? 0 : row.size());
        }
        int weightColumn = Math.max(firstDataColumn, columnCount - 2);
        int contentColumn = Math.max(weightColumn + 1, columnCount - 1);
        List<String> assessmentItems = new ArrayList<>();

        for (int c = firstDataColumn; c < weightColumn; c++) {
            String item = cell(itemRow, c);
            if (StringUtils.isBlank(item) && c < headerRow.size()) {
                item = cell(headerRow, c);
            }
            assessmentItems.add(item);
        }

        for (int r = 2; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            String objectiveText = cell(row, 0);
            if (StringUtils.isBlank(objectiveText) || objectiveText.contains("考核评价项总占比")) {
                continue;
            }
            String link = bookmark(table, r + offset, 0, "CsysRef_");
            // 只改主表文案时，按文档内的唯一书签关联，不要求两张表同步改名；按方案分表时仅在当前方案内匹配。
            List<ParsedObjective> matches = candidateObjectives.stream()
                    .filter(o -> link != null ? link.equals(o.documentKey)
                            : key(objectiveText).equals(key(o.objective.getContent())))
                    .collect(Collectors.toList());
            if (link != null && matches.isEmpty()) {
                // 部分编辑器重写单元格时移除书签：已定方案时可在方案内按文字唯一回退，未定方案时仅回退无书签目标。
                matches = candidateObjectives.stream()
                        .filter(o -> (o.documentKey == null || resolvedTableSchemeId != null)
                                && key(objectiveText).equals(key(o.objective.getContent())))
                        .collect(Collectors.toList());
            }
            if (matches.size() > 1 || (matches.isEmpty() && (link != null ||
                    (!ctx.isNullSchemeMode() && resolvedTableSchemeId == null && ctx.schemes.size() != 1)))) {
                result.issues.add(TeachingPlanImportIssueVo.error("考核评价", objectiveText, "objectiveId",
                        "无法唯一确定考核项对应的课程目标，请核对专业和目标内容"));
                continue;
            }
            ParsedObjective objective = matches.isEmpty() ? null : matches.get(0);
            if (objective != null && !key(objectiveText).equals(key(objective.objective.getContent()))) {
                result.issues.add(TeachingPlanImportIssueVo.warn("考核评价", "第" + (r + offset + 1) + "行", "objectiveId",
                        "两表目标文字不同，按书签保留关联，采用课程目标表中的内容"));
            }
            if (objective == null) {
                objective = new ParsedObjective();
                if (!ctx.isNullSchemeMode()) {
                    objective.objective.setSchemeId(resolvedTableSchemeId != null
                            ? resolvedTableSchemeId : ctx.schemes.get(0).getSchemeId());
                }
                objective.objective.setContent(objectiveText);
                objective.objective.setSourceMode(2);
                objective.objective.setSort(result.objectives.size() + 1);
                result.objectives.add(objective);
            }
            objective.objective.setWeight(parseNumber(cell(row, weightColumn), true, "课程目标权重", r + offset, result));
            for (int c = firstDataColumn; c < weightColumn; c++) {
                String rawWeight = cell(row, c);
                if (StringUtils.isBlank(rawWeight)) {
                    continue;
                }
                ParsedObjectiveAssessment relation = new ParsedObjectiveAssessment();
                int itemIndex = c - firstDataColumn;
                relation.assessmentItem = itemIndex < assessmentItems.size()
                        ? assessmentItems.get(itemIndex) : "";
                String examKey = bookmark(table, 1 + offset, c, "CsysExamRef_");
                if (examKey != null && examKey.contains("_")) {
                    examKey = examKey.substring(0, examKey.indexOf('_'));
                }
                relation.assessment = result.assessmentKeys.get(examKey);
                if (relation.assessment != null && !Objects.equals(relation.assessmentItem, relation.assessment.getAssessmentItem())) {
                    relation.assessmentItem = relation.assessment.getAssessmentItem();
                    result.issues.add(TeachingPlanImportIssueVo.warn("考核评价", "第" + (r + offset + 1) + "行",
                            "assessmentItem", "两表考核项名称不同，按书签关联至「" + relation.assessmentItem + "」"));
                }
                relation.weight = parseNumber(rawWeight, true, "课程目标考核项 " + relation.assessmentItem, r + offset, result);
                relation.assessmentItemContent = cell(row, contentColumn);
                if (StringUtils.isNotBlank(relation.assessmentItem) && relation.weight != null) {
                    objective.assessments.add(relation);
                }
            }
        }
    }

    /** 只在当前课程的候选方案内解析，导出标识与可见小标题冲突时不猜测归属。 */
    private Long resolveSchemeId(XWPFTable table, String section, String schemeTitle, ParseResult result, ParseContext ctx) {
        var properties = table.getCTTbl().getTblPr();
        String caption = properties != null && properties.isSetTblCaption() ? properties.getTblCaption().getVal() : null;
        boolean marked = StringUtils.startsWith(caption, SCHEME_PREFIX);
        String title = key(schemeTitle);
        if (ctx.publicFoundation) {
            if (marked || !title.isEmpty()) {
                result.issues.add(TeachingPlanImportIssueVo.error(section, schemeTitle, "schemeId",
                        "统设课程不能导入按专业区分的表格，请核对培养方案"));
            }
            return null;
        }
        if (ctx.isNullSchemeMode()) {
            if (marked || !title.isEmpty()) {
                result.issues.add(TeachingPlanImportIssueVo.error(section, schemeTitle, "schemeId",
                        "当前课程未关联培养方案，不能导入按专业区分的表格，请核对培养方案"));
            }
            return null;
        }
        if (ctx.schemes == null || ctx.schemes.isEmpty()) {
            result.issues.add(TeachingPlanImportIssueVo.error(section, schemeTitle, "schemeId",
                    "当前课程未关联培养方案，请先在培养方案中挂接该课程后再导入"));
            return null;
        }
        List<Long> matches = ctx.schemes.stream().filter(s -> s != null && s.getSchemeId() != null)
                .filter(s -> !marked || caption.equals(SCHEME_PREFIX + s.getSchemeId()))
                .filter(s -> title.isEmpty() || title.equals(key(buildSchemeTitle(s)))
                        || title.equals("培养方案" + s.getSchemeId()))
                .map(TeachingPlanSchemeVo::getSchemeId).distinct().collect(Collectors.toList());
        if (matches.isEmpty() && !marked && !title.isEmpty()) {
            matches = ctx.schemes.stream().filter(s -> s != null && s.getSchemeId() != null)
                    .filter(s -> StringUtils.isNotBlank(s.getSchemeName()) && title.contains(key(s.getSchemeName())))
                    .map(TeachingPlanSchemeVo::getSchemeId).distinct().collect(Collectors.toList());
        }
        if (matches.size() == 1) return matches.get(0);
        result.issues.add(TeachingPlanImportIssueVo.error(section, schemeTitle, "schemeId",
                (marked ? "文档中的培养方案标识与当前课程或方案小标题不一致" : "无法唯一确定培养方案，请核对方案小标题")
                        + "，可选方案：" + String.join(" / ", availableSchemeTitles(ctx))));
        return null;
    }

    private static String buildSchemeTitle(TeachingPlanSchemeVo s) {
        if (s == null) {
            return "";
        }
        String name = StringUtils.defaultString(s.getSchemeName());
        if (StringUtils.isNotBlank(s.getSchemeVersion())) {
            if (StringUtils.isNotBlank(name)) {
                return name + "（" + s.getSchemeVersion() + "）";
            }
            return s.getSchemeVersion();
        }
        return name;
    }

    /** 全部可用的培养方案小标题（buildSchemeTitle 规则），供问题说明列举。 */
    private List<String> availableSchemeTitles(ParseContext ctx) {
        List<String> titles = new ArrayList<>();
        if (ctx != null && ctx.schemes != null) {
            for (TeachingPlanSchemeVo s : ctx.schemes) {
                if (s == null) {
                    continue;
                }
                String t = buildSchemeTitle(s);
                if (StringUtils.isNotBlank(t)) {
                    titles.add(t);
                }
            }
        }
        return titles;
    }

    private String mapObjectiveType(String typeName, ParseContext ctx) {
        if (StringUtils.isBlank(typeName)) {
            return typeName;
        }
        String code = reverseDict(typeName, "sys_plan_target_type", ctx);
        if (StringUtils.isNotBlank(code) && !code.equals(typeName)) {
            return code;
        }
        if (typeName.contains("知识")) {
            return "知识目标";
        }
        if (typeName.contains("能力")) {
            return "能力目标";
        }
        if (typeName.contains("素质")) {
            return "素质目标";
        }
        return typeName;
    }

    /**
     * 达成设计类型：中文 label -> 字典 sys_plan_target_type 的 value（与前端保存一致）。
     * 字典未匹配时回退中文，避免导入因字典缺失而丢类型。
     */
    private String mapDesignTypeCode(String typeName, ParseContext ctx) {
        if (StringUtils.isBlank(typeName)) {
            return typeName;
        }
        String code = reverseDict(typeName, "sys_plan_target_type", ctx);
        if (StringUtils.isNotBlank(code) && !code.equals(typeName)) {
            return code;
        }
        return typeName;
    }

    private void parseContentsType1(List<List<String>> grid, int offset, ParseResult result) {
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            if (isAllBlank(row)) {
                continue;
            }
            if (isTotal(cell(row, 0))) continue;
            TeachingPlanContent c = new TeachingPlanContent();
            c.setTitle(cell(row, 0));
            c.setContent(cell(row, 1));
            c.setHours(parseNumber(cell(row, 2), false, "教学计划学时", r + offset, result));
            c.setSort(result.contents.size() + 1);
            c.setContentType(1);
            if (StringUtils.isBlank(c.getTitle()) && StringUtils.isBlank(c.getContent())) {
                continue;
            }
            result.contents.add(c);
        }
    }

    private void parseContentsType2(List<List<String>> grid, ParseResult result, ParseContext ctx) {
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            if (isAllBlank(row)) {
                continue;
            }
            if (isTotal(cell(row, 0))) continue;
            TeachingPlanContent c = new TeachingPlanContent();
            // 「模块」列现为字典选择：名称反查编码存 title，非字典名称保留原文（reverseDict 兜底）
            c.setTitle(reverseDict(cell(row, 0), "sys_plan_training_module", ctx));
            c.setContent(cell(row, 1));
            c.setPurpose(cell(row, 2));
            c.setTimeArrange(cell(row, 3));
            c.setSort(result.contents.size() + 1);
            c.setContentType(1);
            if (StringUtils.isBlank(c.getTitle()) && StringUtils.isBlank(c.getContent())) {
                continue;
            }
            result.contents.add(c);
        }
    }

    private void bindDesignScheme(XWPFTable table, int row, int column, TeachingPlanTargetDesign design,
                                  ParseResult result, ParseContext ctx) {
        if (ctx.isNullSchemeMode()) return;
        String marker = bookmark(table, row, column, DESIGN_SCHEME_PREFIX);
        List<Long> ids = ctx.schemes.stream().filter(Objects::nonNull).map(TeachingPlanSchemeVo::getSchemeId)
                .filter(Objects::nonNull).distinct().collect(Collectors.toCollection(ArrayList::new));
        if (marker != null) {
            ids.removeIf(id -> !marker.startsWith(id + "_"));
        } else if (ids.size() > 1) {
            // 旧模板没有书签，仅在前文目标可唯一指向一个专业时回填。
            String objective = key(design.getObjectiveText());
            ids.retainAll(result.objectives.stream()
                    .filter(o -> !objective.isEmpty() && objective.equals(key(o.objective.getContent())))
                    .map(o -> o.objective.getSchemeId()).collect(Collectors.toSet()));
        }
        if (ids.size() == 1) {
            design.setSchemeId(ids.get(0));
        } else {
            result.issues.add(TeachingPlanImportIssueVo.error("六、达成设计", "第" + (row + 1) + "行", "schemeId",
                    "无法确定目标「" + design.getObjectiveText() + "」所属的培养方案，请核对课程目标或使用当前课程导出的文件"));
        }
    }

    private void parseKnowledgeDesign(XWPFTable table, List<List<String>> grid, int headerRow,
                                      ParseResult result, ParseContext ctx) {
        // 新表逐点独立；旧表仍按序号还原多知识点设计。
        boolean numbered = "序号".equals(key(cell(grid.get(0), 0)));
        int offset = numbered ? 1 : 0;
        TeachingPlanTargetDesign current = null;
        List<TeachingPlanTargetDesign.KnowledgePointItem> points = null;
        Integer currentSeq = null;
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            // 单元学时会回填到占位行，不能据此认定知识点已配置设计。
            if (isAllBlank(row) || (!numbered && isPlaceholderDesignRow(row.subList(0, Math.min(7, row.size())), 2))) {
                continue;
            }
            if (numbered && isPlaceholderDesignRow(row, 1)) continue;
            Integer seqNum = numbered ? parseInt(cell(row, 0)) : null;
            boolean newGroup = !numbered || current == null
                    || (seqNum != null && (currentSeq == null || !seqNum.equals(currentSeq)));
            if (newGroup) {
                if (current != null) {
                    finalizeKnowledgeDesign(current, points);
                    result.targetDesigns.add(current);
                }
                current = new TeachingPlanTargetDesign();
                points = new ArrayList<>();
                currentSeq = seqNum;
                current.setDesignTypeCode(mapDesignTypeCode("知识目标", ctx));
                current.setSort(seqNum != null ? seqNum : result.targetDesigns.size() + 1);
                current.setObjectiveText(designImportCell(row, offset + 2, numbered));
                bindDesignScheme(table, r + headerRow, offset + 2, current, result, ctx);
                current.setContentText(designImportCell(row, offset + 3, numbered));
                current.setTeachingLink(reverseDictMulti(designImportCell(row, offset + 4, numbered), "sys_plan_teaching_link", ctx, result, "六、达成设计"));
                current.setTeachingMethod(reverseDictMulti(designImportCell(row, offset + 5, numbered), "sys_plan_teaching_method", ctx, result, "六、达成设计"));
                current.setLearningMethod(reverseDictMulti(designImportCell(row, offset + 6, numbered), "sys_plan_learning_method", ctx, result, "六、达成设计"));
                current.setHours(parseNumber(designImportCell(row, offset + 7, numbered), false, "知识目标学时", r + headerRow, result));
            }
            String unitName = designImportCell(row, offset, numbered);
            String pointName = designImportCell(row, offset + 1, numbered);
            if (points != null && (StringUtils.isNotBlank(unitName) || StringUtils.isNotBlank(pointName))) {
                points.addAll(matchKnowledgePoints(unitName, pointName, ctx, result));
            }
        }
        if (current != null) {
            finalizeKnowledgeDesign(current, points);
            result.targetDesigns.add(current);
        }
    }

    private void finalizeKnowledgeDesign(TeachingPlanTargetDesign design,
                                         List<TeachingPlanTargetDesign.KnowledgePointItem> points) {
        if (points == null) {
            points = new ArrayList<>();
        }
        design.setKnowledgePoints(points);
        if (!points.isEmpty()) {
            TeachingPlanTargetDesign.KnowledgePointItem first = points.get(0);
            design.setKnowledgeUnitId(first.getKnowledgeUnitId());
            design.setKnowledgeUnitName(first.getKnowledgeUnitName());
            design.setKnowledgePointId(first.getKnowledgePointId());
            design.setKnowledgePointName(first.getKnowledgePointName());
        }
    }

    /**
     * 匹配课程知识单元与知识点。
     * 支持 Word 将同一知识单元下的多个知识点合并写在一格（如「认识海洋科学、海洋概观、人类与海洋」），
     * 按当前课程知识体系自动拆分绑定为多条 KnowledgePointItem，共用该行的目标/内容/教法/学法/学时。
     */
    private List<TeachingPlanTargetDesign.KnowledgePointItem> matchKnowledgePoints(
            String unitName, String pointName, ParseContext ctx, ParseResult result) {
        TeachingPlanTargetDesign.KnowledgePointItem rawItem = new TeachingPlanTargetDesign.KnowledgePointItem();
        rawItem.setKnowledgeUnitName(unitName);
        rawItem.setKnowledgePointName(pointName);
        if (StringUtils.isBlank(unitName) || ctx.knowledgeUnits == null) {
            return Collections.singletonList(rawItem);
        }
        List<CourseKnowledgeUnitVo> units = ctx.knowledgeUnits.stream().filter(Objects::nonNull)
                .filter(u -> key(unitName).equals(key(u.getName()))).collect(Collectors.toList());
        if (units.size() != 1) {
            result.issues.add(TeachingPlanImportIssueVo.warn("六、达成设计", unitName, "knowledgeUnit",
                    "无法唯一匹配课程知识单元「" + unitName + "」，保留原文。请核对课程知识体系，否则再次导出可能不显示该行"));
            return Collections.singletonList(rawItem);
        }
        CourseKnowledgeUnitVo unit = units.get(0);
        rawItem.setKnowledgeUnitId(unit.getId());
        if (StringUtils.isBlank(pointName)) {
            return Collections.singletonList(rawItem);
        }
        List<CourseKnowledgePointVo> unitPoints = unit.getKnowledgePoints() == null
                ? Collections.emptyList()
                : unit.getKnowledgePoints().stream()
                        .filter(p -> p != null && StringUtils.isNotBlank(p.getName()))
                        .collect(Collectors.toList());
        // 1) 整格精确匹配优先（避免知识点本身含顿号时被误拆）
        List<CourseKnowledgePointVo> exactMatches = unitPoints.stream()
                .filter(p -> key(pointName).equals(key(p.getName()))).collect(Collectors.toList());
        if (exactMatches.size() == 1) {
            rawItem.setKnowledgePointId(exactMatches.get(0).getId());
            return Collections.singletonList(rawItem);
        }
        if (exactMatches.size() > 1) {
            result.issues.add(TeachingPlanImportIssueVo.warn("六、达成设计", unitName, "knowledgePoint",
                    "在「" + unitName + "」中无法唯一匹配知识点「" + pointName + "」，保留原文。再次导出可能不显示该行"));
            return Collections.singletonList(rawItem);
        }

        // 2) 收集该知识单元下名称唯一的候选知识点，按规范化长度降序排列（贪心最长前缀优先）
        Map<String, List<CourseKnowledgePointVo>> byKey = new LinkedHashMap<>();
        for (CourseKnowledgePointVo p : unitPoints) {
            String k = key(p.getName());
            if (!k.isEmpty()) {
                byKey.computeIfAbsent(k, ignored -> new ArrayList<>()).add(p);
            }
        }
        List<CourseKnowledgePointVo> uniqueCandidates = byKey.values().stream()
                .filter(list -> list.size() == 1)
                .map(list -> list.get(0))
                .sorted((a, b) -> Integer.compare(key(b.getName()).length(), key(a.getName()).length()))
                .collect(Collectors.toList());

        List<TeachingPlanTargetDesign.KnowledgePointItem> matched = new ArrayList<>();
        Set<Long> matchedIds = new HashSet<>();
        List<String> unmatchedSegments = new ArrayList<>();
        String remaining = pointName.trim();
        while (!remaining.isEmpty()) {
            remaining = stripKnowledgeLeading(remaining);
            if (remaining.isEmpty()) {
                break;
            }
            // 2a) 先尝试在段首贪心匹配完整知识点名称（兼容知识点自身包含顿号/逗号）
            CourseKnowledgePointVo prefixHit = null;
            int prefixConsumed = -1;
            for (CourseKnowledgePointVo cand : uniqueCandidates) {
                int end = matchKnowledgePrefix(remaining, cand.getName());
                if (end > 0 && (end == remaining.length() || isDictDelimiter(remaining.charAt(end)))) {
                    prefixHit = cand;
                    prefixConsumed = end;
                    break;
                }
            }
            if (prefixHit != null) {
                if (prefixHit.getId() == null || matchedIds.add(prefixHit.getId())) {
                    matched.add(buildMatchedPointItem(unit, prefixHit));
                }
                remaining = remaining.substring(prefixConsumed);
                continue;
            }
            // 2b) 按分隔符切出当前片段并尝试匹配
            int delimIdx = indexOfDictDelimiter(remaining);
            String segment = stripKnowledgeLeading(delimIdx < 0 ? remaining : remaining.substring(0, delimIdx)).trim();
            remaining = delimIdx < 0 ? "" : remaining.substring(delimIdx + 1);
            if (segment.isEmpty()) {
                continue;
            }
            String segKey = key(segment);
            CourseKnowledgePointVo exactSeg = uniqueCandidates.stream()
                    .filter(c -> segKey.equals(key(c.getName())))
                    .findFirst().orElse(null);
            if (exactSeg != null) {
                if (exactSeg.getId() == null || matchedIds.add(exactSeg.getId())) {
                    matched.add(buildMatchedPointItem(unit, exactSeg));
                }
                continue;
            }
            // 2c) 兼容带动词前缀的片段（如「认识海洋科学」→ 唯一包含知识点「海洋科学」）
            CourseKnowledgePointVo containedHit = findUniqueContainedKnowledgePoint(segKey, uniqueCandidates);
            if (containedHit != null) {
                if (containedHit.getId() == null || matchedIds.add(containedHit.getId())) {
                    matched.add(buildMatchedPointItem(unit, containedHit));
                }
            } else {
                unmatchedSegments.add(segment);
            }
        }

        if (matched.isEmpty()) {
            result.issues.add(TeachingPlanImportIssueVo.warn("六、达成设计", unitName, "knowledgePoint",
                    "在「" + unitName + "」中无法唯一匹配知识点「" + pointName + "」，保留原文。再次导出可能不显示该行"));
            return Collections.singletonList(rawItem);
        }
        for (String seg : unmatchedSegments) {
            result.issues.add(TeachingPlanImportIssueVo.warn("六、达成设计", unitName, "knowledgePoint",
                    "在「" + unitName + "」中无法唯一匹配知识点「" + seg + "」，其余 " + matched.size()
                            + " 个知识点已自动拆分绑定，该项保留原文"));
            TeachingPlanTargetDesign.KnowledgePointItem fallback = new TeachingPlanTargetDesign.KnowledgePointItem();
            fallback.setKnowledgeUnitId(unit.getId());
            fallback.setKnowledgeUnitName(unit.getName());
            fallback.setKnowledgePointName(seg);
            matched.add(fallback);
        }
        return matched;
    }

    private TeachingPlanTargetDesign.KnowledgePointItem buildMatchedPointItem(
            CourseKnowledgeUnitVo unit, CourseKnowledgePointVo point) {
        TeachingPlanTargetDesign.KnowledgePointItem item = new TeachingPlanTargetDesign.KnowledgePointItem();
        item.setKnowledgeUnitId(unit.getId());
        item.setKnowledgeUnitName(unit.getName());
        item.setKnowledgePointId(point.getId());
        item.setKnowledgePointName(point.getName());
        return item;
    }

    /** 清理知识点前导分隔符与序号前缀（如 1. / 1、 / (1) / ①）。 */
    private String stripKnowledgeLeading(String text) {
        if (text == null) {
            return "";
        }
        String s = text.replaceFirst("^[、,，;；\\r\\n\\s]+", "");
        s = s.replaceFirst("^(?:\\d+[.．、)）]|[（(]\\d+[）)]|[①-⑳])\\s*", "");
        return s.trim();
    }

    /** 忽略空白和全半角差异的前缀匹配，命中返回在 text 中消费的结束下标，否则返回 -1。 */
    private int matchKnowledgePrefix(String text, String candidate) {
        String candKey = key(candidate);
        if (StringUtils.isBlank(text) || candKey.isEmpty()) {
            return -1;
        }
        int ti = 0;
        int ci = 0;
        while (ci < candKey.length()) {
            while (ti < text.length() && (Character.isWhitespace(text.charAt(ti)) || text.charAt(ti) == '\u00A0')) {
                ti++;
            }
            if (ti >= text.length()) {
                return -1;
            }
            String normChar = key(String.valueOf(text.charAt(ti)));
            if (normChar.isEmpty()) {
                ti++;
                continue;
            }
            if (!candKey.startsWith(normChar, ci)) {
                return -1;
            }
            ci += normChar.length();
            ti++;
        }
        return ti;
    }

    /** 在同一单元的唯一候选中查找被 segKey 唯一包含的知识点（过滤被更长命中覆盖的子串，且限制多余前缀长度）。 */
    private CourseKnowledgePointVo findUniqueContainedKnowledgePoint(
            String segKey, List<CourseKnowledgePointVo> uniqueCandidates) {
        if (segKey.length() < 2) {
            return null;
        }
        List<CourseKnowledgePointVo> hits = new ArrayList<>();
        for (CourseKnowledgePointVo cand : uniqueCandidates) {
            String candKey = key(cand.getName());
            if (candKey.length() < 2 || segKey.length() > candKey.length() + 6) {
                continue;
            }
            if (segKey.contains(candKey)) {
                boolean coveredByLonger = hits.stream().anyMatch(h -> key(h.getName()).contains(candKey));
                if (!coveredByLonger) {
                    hits.add(cand);
                }
            }
        }
        return hits.size() == 1 ? hits.get(0) : null;
    }

    private void parseAbilityQualityDesign(XWPFTable table, List<List<String>> grid, int headerRow,
                                           String designType, ParseResult result, ParseContext ctx) {
        boolean numbered = "序号".equals(key(cell(grid.get(0), 0)));
        int offset = numbered ? 1 : 0;
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            if (isAllBlank(row)) {
                continue;
            }
            String objectiveText = designImportCell(row, offset, numbered);
            if (numbered ? StringUtils.isBlank(objectiveText) && StringUtils.isBlank(cell(row, offset + 1))
                    : isPlaceholderDesignRow(row, 0)) {
                continue;
            }
            TeachingPlanTargetDesign d = new TeachingPlanTargetDesign();
            d.setDesignTypeCode(designType);
            Integer seq = numbered ? parseInt(cell(row, 0)) : null;
            d.setSort(seq != null ? seq : result.targetDesigns.size() + 1);
            d.setObjectiveText(objectiveText);
            bindDesignScheme(table, r + headerRow, offset, d, result, ctx);
            d.setObservationPoint(designImportCell(row, offset + 1, numbered));
            d.setContentText(designImportCell(row, offset + 2, numbered));
            d.setTeachingDesign(designImportCell(row, offset + 3, numbered));
            result.targetDesigns.add(d);
        }
    }

    private String designImportCell(List<String> row, int column, boolean numbered) {
        String value = cell(row, column);
        return !numbered && "-".equals(value) ? "" : value;
    }

    private boolean isPlaceholderDesignRow(List<String> row, int start) {
        for (int c = start; c < row.size(); c++) {
            if (StringUtils.isNotBlank(designImportCell(row, c, false))) return false;
        }
        return true;
    }

    private void parsePracticeItems(XWPFTable table, TeachingPlanImportTable data, ParseResult result) {
        List<List<String>> grid = data.rows;
        // 序号|项目名称|主要内容与教学设计（合并行）
        String lastSeq = null;
        String lastName = null;
        ParsedPracticeItem current = null;
        int detailSort = 1;
        int start = key(cell(grid.get(0), 0)).endsWith("项目名称") ? 0 : 1;
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            if (isAllBlank(row)) continue;
            String seq = start == 0 ? "" : cell(row, 0);
            String name = cell(row, start);
            String detailLabel = cell(row, start + 1);
            String detailContent = cell(row, start + 2);
            // 生成器会纵向合并序号/名称；tableToGrid 可能把 continue 格回填为上一行文本。
            // 只有序号或名称相较上一项目发生变化时才创建新项目。
            boolean newItem = current == null
                    || (StringUtils.isNotBlank(seq) && StringUtils.isNotBlank(lastSeq) && !seq.equals(lastSeq))
                    || (StringUtils.isNotBlank(name) && StringUtils.isNotBlank(lastName) && !name.equals(lastName));
            if (newItem || current == null) {
                if (current != null && StringUtils.isNotBlank(current.item.getName())) {
                    result.practiceItems.add(current);
                }
                current = new ParsedPracticeItem();
                current.documentKey = bookmark(table, r + data.offset, start, "CsysProject_");
                String effectiveName = StringUtils.defaultIfBlank(name, lastName);
                String effectiveSeq = StringUtils.defaultIfBlank(seq, lastSeq);
                current.item.setName(effectiveName);
                current.item.setSort(parseInt(effectiveSeq) != null
                        ? parseInt(effectiveSeq)
                        : result.practiceItems.size() + 1);
                detailSort = 1;
            }
            if (StringUtils.isNotBlank(seq)) {
                lastSeq = seq;
            }
            if (StringUtils.isNotBlank(name)) {
                lastName = name;
            }
            if ((StringUtils.isNotBlank(detailLabel) || StringUtils.isNotBlank(detailContent)) && current != null) {
                TeachingPlanPracticeItemDetail d = new TeachingPlanPracticeItemDetail();
                int colon = indexOfColon(detailLabel);
                if (colon > 0) {
                    String label = detailLabel.substring(0, colon).trim();
                    String content = StringUtils.defaultIfBlank(detailContent,
                            detailLabel.substring(colon + 1).trim());
                    d.setDetailType(DETAIL_LABEL_TO_CODE.getOrDefault(label, label));
                    d.setContent(content);
                } else {
                    String label = detailLabel.trim();
                    d.setDetailType(DETAIL_LABEL_TO_CODE.getOrDefault(label, label));
                    d.setContent(detailContent);
                }
                d.setSort(detailSort++);
                current.details.add(d);
            }
        }
        if (current != null && StringUtils.isNotBlank(current.item.getName())) {
            result.practiceItems.add(current);
        }
    }

    private void parseExperimentArrangement(XWPFTable table, TeachingPlanImportTable data, ParseResult result) {
        List<List<String>> grid = data.project("实验项目名称", "序号", "实验项目名称", "学时",
                "分组情况", "实验性质", "修读性质", "备注");
        int offset = data.offset;
        // 序号|实验项目名称|学时|分组情况|实验性质|修读性质|备注
        Map<String, ParsedPracticeItem> byName = new HashMap<>();
        for (ParsedPracticeItem p : result.practiceItems) {
            if (p.item != null && StringUtils.isNotBlank(p.item.getName())) {
                byName.put(p.item.getName().trim(), p);
            }
        }
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            String name = cell(row, 1);
            if (StringUtils.isBlank(name) || isTotal(name)) continue;
            String link = bookmark(table, r + offset, data.labels.indexOf("实验项目名称"), "CsysSchedule_");
            ParsedPracticeItem p = link == null ? null : result.practiceItems.stream()
                    .filter(item -> link.equals(item.documentKey)).findFirst().orElse(null);
            if (p == null) {
                p = byName.get(name.trim());
            } else if (!name.equals(p.item.getName())) {
                result.issues.add(TeachingPlanImportIssueVo.warn("实施安排", "第" + (r + offset + 1) + "行",
                        "name", "两表项目名称不同，按书签关联，采用主要内容表的名称「" + p.item.getName() + "」"));
            }
            if (p == null) {
                p = new ParsedPracticeItem();
                p.item.setName(name.trim());
                p.item.setSort(result.practiceItems.size() + 1);
                result.practiceItems.add(p);
                byName.put(name.trim(), p);
            }
            p.item.setHours(parseNumber(cell(row, 2), false, "教学计划学时", r + offset, result));
            p.item.setGroupInfo(cell(row, 3));
            p.item.setExperimentNature(cell(row, 4));
            p.item.setStudyNature(cell(row, 5));
        }
    }

    private void parseAssessments(XWPFTable table, TeachingPlanImportTable data, ParseResult result, ParseContext ctx) {
        List<List<String>> grid = data.rows;
        List<String> labels = new ArrayList<>(data.labels);
        boolean isOutcome = labels.contains("成果类型");
        // 课程表的「考核项目」跨类别和项目两列，数据行比表头多一格。
        if (!isOutcome && "考核项目".equals(labels.get(0)) && !labels.contains("考核类别")) {
            if (grid.stream().skip(1).anyMatch(row -> row.size() == data.labels.size() + 1
                    && (result.docType == DOC_TYPE_COURSE || assessmentCategory(cell(row, 0)) != null))) {
                labels.add(0, "考核类别");
            } else if (result.docType == DOC_TYPE_COURSE && labels.size() > 1 && labels.get(1).isEmpty()) {
                // 在 Word 里拆分了横向合并的表头。
                labels.set(0, "考核类别");
                labels.set(1, "考核项目");
            }
        }
        String itemLabel = isOutcome ? "成果形式" : labels.contains("实验项目名称") ? "实验项目名称" : "考核项目";
        int itemColumn = labels.indexOf(itemLabel);
        int categoryColumn = labels.indexOf("考核类别");
        int weightColumn = labels.indexOf("权重");
        int standardColumn = labels.indexOf(labels.contains("评价标准") ? "评价标准" : "评价准则");
        if (itemColumn < 0 || itemColumn != labels.lastIndexOf(itemLabel) || weightColumn != labels.lastIndexOf("权重")) {
            result.issues.add(TeachingPlanImportIssueVo.error(data.location, "第" + (data.offset + 1) + "行", "header",
                    "无法唯一识别考核项目或权重，请核对表头中的「" + itemLabel + "」和「权重」"));
            return;
        }
        Integer lastCategory = defaultAssessmentCategory(result.docType);
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            if (isAllBlank(row)) continue;
            String first = key(cell(row, 0));
            if (isTotal(first) || isTotal(cell(row, itemColumn))) continue;
            if ("计分规则".equals(first) || "项目计分规则".equals(first)) {
                String rule = cell(row, 1);
                if (!isOutcome || !CourseTeachingPlanGenerator.PROJECT_SCORE_EXAMPLE.equals(rule)) {
                    result.scoreRule = rule;
                }
                continue;
            }
            TeachingPlanAssessment a = new TeachingPlanAssessment();
            a.setAssessmentItem(cell(row, itemColumn));
            a.setWeight(parseNumber(cell(row, weightColumn), true, "考核评价", r + data.offset, result));
            a.setStandard(rawCell(row, standardColumn));
            if (isOutcome) {
                a.setOutcomeType(parseOutcomeType(cell(row, labels.indexOf("成果类型")), ctx));
                a.setAssessedContent(cell(row, labels.indexOf("评价的知识和能力")));
                a.setAssessmentCategory(5);
            } else {
                String category = key(cell(row, categoryColumn));
                // 只有留空的续行可以继承上一组。未识别的新类别不能划入前一组。
                if (!category.isEmpty()) {
                    lastCategory = assessmentCategory(category);
                    if (lastCategory == null) {
                        result.issues.add(TeachingPlanImportIssueVo.error(data.location,
                                "第" + (r + data.offset + 1) + "行", "assessmentCategory",
                                "无法识别考核类别「" + category + "」，请填写终结性考核或过程性考核（形成性考核）"));
                    }
                }
                a.setAssessmentCategory(lastCategory);
                a.setMethod(cell(row, labels.indexOf("考核方式")));
                splitMechanism(cell(row, labels.indexOf("评定机制")), a);
            }
            // 模板会预置成果类型空行；仅有类型、没有任何用户填写内容时不落库。
            if (isOutcome && StringUtils.isBlank(a.getAssessmentItem())
                    && StringUtils.isBlank(a.getAssessedContent()) && a.getWeight() == null
                    && StringUtils.isBlank(a.getStandard())) {
                continue;
            }
            if (!isOutcome && StringUtils.isBlank(a.getAssessmentItem())) {
                continue;
            }
            if (!isOutcome) {
                a.setStandard(AssessmentCriteriaCodec.fromWord(a.getStandard(),
                        AssessmentCriteriaCodec.effectiveMechanism(a), ctx.dictLabelToValue));
                a.setMechanism(AssessmentCriteriaCodec.mechanismFromWord(a.getMechanism(), ctx.dictLabelToValue));
                a.setScoreSystem(AssessmentCriteriaCodec.mechanismFromWord(a.getScoreSystem(), ctx.dictLabelToValue));
            }
            a.setSort(result.assessments.size() + 1);
            result.assessments.add(a);
            String link = bookmark(table, r + data.offset, itemColumn, "CsysExam_");
            if (link != null && result.assessmentKeys.putIfAbsent(link, a) != null) {
                result.issues.add(TeachingPlanImportIssueVo.error(data.location, "第" + (r + data.offset + 1) + "行",
                        "assessmentItem", "考核项书签重复，请核对复制的考核行"));
            }
        }
    }

    private Integer assessmentCategory(String raw) {
        switch (key(raw).replaceFirst(":$", "")) {
            case "终结性考核": case "总结性考核": case "终结性": case "总结性": return 1;
            case "过程性考核": case "形成性考核": case "过程性": case "形成性": return 2;
            default: return null;
        }
    }

    private Integer defaultAssessmentCategory(int docType) {
        if (docType == DOC_TYPE_EXPERIMENT_COURSE) {
            return 3;
        }
        if (docType == DOC_TYPE_PRACTICE_SUBJECT) {
            return 4;
        }
        return null;
    }

    private Integer parseOutcomeType(String value, ParseContext ctx) {
        String code = reverseDict(value, "sys_plan_outcome_type", ctx);
        Integer parsed = parseInt(code);
        if (parsed != null) {
            return parsed;
        }
        if ("个人成果".equals(value)) {
            return 1;
        }
        if ("团队成果".equals(value)) {
            return 2;
        }
        if ("过程成果".equals(value) || "过程表现".equals(value)) {
            return 3;
        }
        return null;
    }

    private void splitMechanism(String raw, TeachingPlanAssessment a) {
        if (StringUtils.isBlank(raw)) {
            return;
        }
        String[] parts = raw.split("\\s*/\\s*", 2);
        if (parts.length == 2) {
            a.setMechanism(parts[0].trim());
            a.setScoreSystem(parts[1].trim());
        } else {
            a.setMechanism(raw.trim());
        }
    }

    private void parseTextbooks(List<List<String>> grid, ParseResult result, ParseContext ctx) {
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            if (isAllBlank(row)) {
                continue;
            }
            TeachingPlanTextbook b = new TeachingPlanTextbook();
            b.setMaterialNature(reverseDict(cell(row, 0), "sys_textbook_nature", ctx));
            b.setName(cell(row, 1));
            b.setFirstAuthor(cell(row, 2));
            b.setEdition(cell(row, 3));
            b.setPublisher(cell(row, 4));
            b.setPublishTime(cell(row, 5));
            b.setIsbn(cell(row, 6));
            b.setPublishMethod(reverseDict(cell(row, 7), "sys_publication_method", ctx));
            b.setSecurityClassification(reverseDict(cell(row, 8), "sys_textbook_security_classification", ctx));
            b.setPoliticalTheoryTextbook(reverseDict(cell(row, 9), "sys_textbook_political_theory", ctx));
            b.setTextbookSource(reverseDict(cell(row, 10), "sys_textbook_source", ctx));
            if (StringUtils.isBlank(b.getName()) && StringUtils.isBlank(b.getMaterialNature())) {
                continue;
            }
            b.setSort(result.textbooks.size() + 1);
            result.textbooks.add(b);
        }
    }

    private void parseConditions(List<List<String>> grid, ParseResult result, ParseContext ctx) {
        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            if (isAllBlank(row)) {
                continue;
            }
            TeachingPlanCondition c = new TeachingPlanCondition();
            c.setConditionType(reverseDict(cell(row, 0), "sys_condition_type", ctx));
            c.setRequirement(cell(row, 1));
            if (StringUtils.isBlank(c.getConditionType()) && StringUtils.isBlank(c.getRequirement())) {
                continue;
            }
            c.setSort(result.conditions.size() + 1);
            result.conditions.add(c);
        }
    }

    /**
     * 解析 type3 实验课程任务背景表（对标 parseObjectives，数据驱动多条）。
     * 表结构：任务背景描述 | 技术目标 | 能力目标 | 支撑的毕业要求，每条任务背景一行。
     * 毕业要求单元格按顿号/逗号拆分为候选名称，落库时在 persistImportData 匹配绑定。
     */
    private void parseTaskBackgroundTable(XWPFTable table, List<List<String>> grid, String schemeTitle,
                                          ParseResult result, ParseContext ctx) {
        if (grid.stream().skip(1).noneMatch(row -> StringUtils.isNotBlank(cell(row, 0)))) return;
        Long schemeId = resolveSchemeId(table, "三、任务背景与目标", schemeTitle, result, ctx);
        if (!ctx.isNullSchemeMode() && schemeId == null) return;

        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            String backgroundDesc = cell(row, 0);
            if (StringUtils.isBlank(backgroundDesc) || isAllBlank(row)) {
                continue;
            }
            String technicalGoal = cell(row, 1);
            String abilityGoal = cell(row, 2);
            if (StringUtils.isBlank(technicalGoal)) {
                result.issues.add(TeachingPlanImportIssueVo.error("三、任务背景与目标", backgroundDesc,
                        "technicalGoal", "技术目标不能为空，该行任务背景已跳过"));
                continue;
            }
            if (StringUtils.isBlank(abilityGoal)) {
                result.issues.add(TeachingPlanImportIssueVo.error("三、任务背景与目标", backgroundDesc,
                        "abilityGoal", "能力目标不能为空，该行任务背景已跳过"));
                continue;
            }
            addParsedTaskBackground(result, schemeTitle, schemeId, backgroundDesc,
                    technicalGoal, abilityGoal, cell(row, 3));
        }
    }

    private void addParsedTaskBackground(ParseResult result, String schemeTitle, Long schemeId,
                                         String backgroundDesc, String technicalGoal, String abilityGoal,
                                         String refs) {
        ParsedTaskBackground ptb = new ParsedTaskBackground();
        ptb.schemeTitle = schemeTitle;
        ptb.taskBackground.setSchemeId(schemeId);
        ptb.taskBackground.setBackgroundDesc(backgroundDesc.trim());
        ptb.taskBackground.setTechnicalGoal(technicalGoal.trim());
        ptb.taskBackground.setAbilityGoal(abilityGoal.trim());
        ptb.taskBackground.setSort(result.taskBackgrounds.size() + 1);
        if (StringUtils.isNotBlank(refs)) {
            ptb.graduationRaw = refs.trim();
            for (String part : refs.split("[、,，;；]")) {
                String name = part == null ? "" : part.trim();
                if (StringUtils.isNotBlank(name) && !ptb.graduationNames.contains(name)) {
                    ptb.graduationNames.add(name);
                }
            }
        }
        result.taskBackgrounds.add(ptb);
    }

    /**
     * 解析 type2 实践训练课目训练目的表（对标 parseTaskBackgroundTable，数据驱动多条）。
     * 表结构：训练目的 | 支撑毕业要求，每条训练目的一行。
     * 毕业要求单元格按顿号/逗号拆分为候选名称，落库时在 persistImportData 匹配绑定。
     */
    private void parseTrainingPurposeTable(XWPFTable table, List<List<String>> grid, String schemeTitle,
                                           ParseResult result, ParseContext ctx) {
        if (grid.stream().skip(1).noneMatch(row -> StringUtils.isNotBlank(cell(row, 0)))) return;
        Long schemeId = resolveSchemeId(table, "二、训练目的与支撑毕业要求", schemeTitle, result, ctx);
        if (!ctx.isNullSchemeMode() && schemeId == null) return;

        for (int r = 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            String purpose = cell(row, 0);
            if (StringUtils.isBlank(purpose) || isAllBlank(row)) {
                continue;
            }
            ParsedTrainingPurpose ptp = new ParsedTrainingPurpose();
            ptp.schemeTitle = schemeTitle;
            ptp.purpose.setSchemeId(schemeId);
            ptp.purpose.setPurpose(purpose.trim());
            ptp.purpose.setSort(result.trainingPurposes.size() + 1);
            String refs = cell(row, 1);
            if (StringUtils.isNotBlank(refs)) {
                ptp.graduationRaw = refs.trim();
                for (String part : refs.split("[、,，;；]")) {
                    String name = part == null ? "" : part.trim();
                    if (StringUtils.isNotBlank(name) && !ptp.graduationNames.contains(name)) {
                        ptp.graduationNames.add(name);
                    }
                }
            }
            result.trainingPurposes.add(ptp);
        }
    }

    private void parseLabelContentTable(List<List<String>> grid, ParseResult result) {
        for (List<String> row : grid) {
            String label = key(cell(row, 0));
            String value = cell(row, 1);
            if (StringUtils.isBlank(label)) {
                continue;
            }
            // 「支撑的课程目标或训练目的」「涉及的知识体系或训练内容」：type4 实践项目第二节支撑绑定，
            // 解析为单元格原文（落库时匹配候选重建绑定），不再进 sections。
            // 「配套支撑课程」「团队规模」为只读展示行，不导入。
            if (label.contains("配套支撑课程") || label.contains("团队规模")) {
                continue;
            }
            if (label.contains("支撑的课程目标") || label.contains("支撑课程目标")) {
                if (StringUtils.isNotBlank(value)) {
                    result.supportObjectiveRaw = value.trim();
                }
                continue;
            }
            if (label.contains("涉及的知识体系") || label.contains("知识体系")) {
                if (StringUtils.isNotBlank(value)) {
                    result.supportContentRaw = value.trim();
                }
                continue;
            }
            if (StringUtils.isBlank(value)) {
                continue;
            }
            TeachingPlanSection s = new TeachingPlanSection();
            s.setSectionTitle(label.trim());
            s.setSectionCode(mapSectionCode(label, result.sections.size() + 1));
            s.setContent(value.trim());
            s.setSort(result.sections.size() + 1);
            result.sections.add(s);
        }
    }

    /**
     * 解析组织实施表，按表头区分两种布局：
     * type2「五、组织实施」：组织方式行 + 实施步骤|阶段划分|有关要求 表头 + 步骤行。
     *   步骤行 C0=实施步骤(字典 label，竖向合并空则继承上行)、C1=阶段划分、C2=有关要求；
     *   历史字段映射：C0 反查编码存 stage_name，C1 存 step_name；组织方式行存为 section(organize_way)。
     * type4「三、组织与实施」：团队组织与管理 + 项目实施|项目步骤|有关要求 表头 + 步骤行。
     *   步骤行 C1=stepName、C2=requirement；C0 非空且非项目实施视为下一分组，结束步骤区。
     */
    private boolean parseOrganizationSteps(List<List<String>> grid, ParseResult result, ParseContext ctx) {
        // 定位表头行，判断布局
        int headerRow = -1;
        boolean type2Layout = false;
        for (int r = 0; r < Math.min(grid.size(), 5); r++) {
            String c0 = key(cell(grid.get(r), 0));
            String c1 = key(cell(grid.get(r), 1));
            if ("实施步骤".equals(c0) || "实施步骤".equals(c1)) {
                headerRow = r;
                type2Layout = "阶段划分".equals(c1) || "阶段划分".equals(cell(grid.get(r), 2));
                break;
            }
            if ("项目实施".equals(c0) || "项目步骤".equals(c0) || "项目步骤".equals(c1)) {
                headerRow = r;
                type2Layout = false;
                break;
            }
        }
        if (headerRow < 0) return false;
        if (type2Layout) {
            parseOrganizationStepsType2(grid, headerRow, result, ctx);
        } else {
            parseOrganizationStepsType4(grid, result);
        }
        return true;
    }

    /** type2 组织实施表解析：第二行为固定表头，其后按“实施步骤(字典)|阶段划分|有关要求”读取数据。 */
    private void parseOrganizationStepsType2(List<List<String>> grid, int headerRow,
                                             ParseResult result, ParseContext ctx) {
        // 组织方式行（表头行之前）：C0=组织方式，C1=说明文本 -> section(organize_way)
        for (int r = 0; r < headerRow && r < grid.size(); r++) {
            if ("组织方式".equals(key(cell(grid.get(r), 0)))) {
                String content = cell(grid.get(r), 1);
                if (StringUtils.isNotBlank(content)) {
                    TeachingPlanSection s = new TeachingPlanSection();
                    s.setSectionTitle("组织方式");
                    s.setSectionCode("organize_way");
                    s.setContent(content);
                    s.setSort(result.sections.size() + 1);
                    result.sections.add(s);
                }
            }
        }
        // 数据行：C0=实施步骤(label，合并空则继承上行)、C1=阶段划分、C2=有关要求
        String carryImplementationStep = null;
        int idx = 0;
        for (int r = headerRow + 1; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            String c0 = cell(row, 0);
            String stageDivision = cell(row, 1);
            String req = row.size() > 2 ? cell(row, 2) : "";
            if (StringUtils.isNotBlank(c0) && !"实施步骤".equals(c0)) {
                carryImplementationStep = c0;
            }
            if (StringUtils.isBlank(stageDivision) && StringUtils.isBlank(req)) {
                continue;
            }
            TeachingPlanProcessStep step = new TeachingPlanProcessStep();
            // 历史字段映射：实施步骤 label 反查编码存 stage_name，阶段划分存 step_name
            step.setStageName(reverseDict(carryImplementationStep, "sys_plan_implementation_step", ctx));
            step.setStepName(stageDivision);
            step.setRequirement(req);
            step.setSort(++idx);
            result.processSteps.add(step);
        }
    }

    /**
     * type4 组织与实施表解析：
     *   团队组织与管理 | 团队规模 | <值>  -> section(sectionTitle=团队规模)
     *   (合并)        | 分工方式 | <值>  -> section(sectionTitle=分工方式)
     *   项目实施      | 项目步骤 | 有关要求 -> 表头(跳过)
     *   (合并)        | <stepName> | <requirement> -> processStep
     */
    private void parseOrganizationStepsType4(List<List<String>> grid, ParseResult result) {
        // 1) 团队规模 / 分工方式：按 C1 标签取 C2 值，存为 section
        for (List<String> row : grid) {
            String c1 = key(cell(row, 1));
            String c2 = row.size() > 2 ? cell(row, 2) : "";
            if ("团队规模".equals(c1) || "分工方式".equals(c1)) {
                if (StringUtils.isBlank(c2)) {
                    continue;
                }
                TeachingPlanSection s = new TeachingPlanSection();
                s.setSectionTitle(c1);
                s.setSectionCode("团队规模".equals(c1) ? "team_scale" : "division");
                s.setContent(c2);
                s.setSort(result.sections.size() + 1);
                result.sections.add(s);
            }
        }
        // 2) 项目步骤数据行：定位「项目实施」表头行，其后每行 C1=stepName、C2=requirement
        int start = -1;
        for (int r = 0; r < grid.size(); r++) {
            String c0 = key(cell(grid.get(r), 0));
            String c1 = key(cell(grid.get(r), 1));
            if ("项目实施".equals(c0) || "项目步骤".equals(c0) || "项目步骤".equals(c1)
                    || "实施步骤".equals(c0) || "实施步骤".equals(c1)) {
                start = r + 1;
                break;
            }
        }
        if (start < 0) {
            return;
        }
        int idx = 0;
        for (int r = start; r < grid.size(); r++) {
            List<String> row = grid.get(r);
            String stepName = cell(row, 1);
            String req = row.size() > 2 ? cell(row, 2) : cell(row, 1);
            // 遇到下一个分组/表头（如非空 C0 且非项目实施）则结束步骤区
            String c0 = key(cell(row, 0));
            if (StringUtils.isNotBlank(c0) && !"项目实施".equals(c0) && !"实施步骤".equals(c0)) {
                break;
            }
            if (StringUtils.isBlank(stepName) && StringUtils.isBlank(req)) {
                continue;
            }
            TeachingPlanProcessStep step = new TeachingPlanProcessStep();
            step.setStepName(stepName);
            step.setRequirement(req);
            step.setSort(++idx);
            result.processSteps.add(step);
        }
    }

    // ============================ detect type ============================

    /** 允许封面、空白和全角字符，但不能将多份计划拼接后覆盖到同一课程。 */
    private int detectDocType(XWPFDocument doc, ParseResult result, Integer expected) {
        List<TeachingPlanImportIssueVo> issues = result.issues;
        Integer detected = null;
        String title = null;
        boolean bodyStarted = false;
        List<IBodyElement> elements = doc.getBodyElements();
        for (int i = 0; i < elements.size(); i++) {
            IBodyElement element = elements.get(i);
            if (element instanceof XWPFTable) {
                if (detected != null) bodyStarted = true;
                continue;
            }
            if (!(element instanceof XWPFParagraph)) continue;
            String text = key(((XWPFParagraph) element).getText());
            if (text.isEmpty() || text.length() > 150) continue;
            Integer type = titleType(text);
            if (type == null) continue;
            if (detected != null && (bodyStarted || !type.equals(detected)
                    || (!text.equals(title) && title.startsWith("《") && text.startsWith("《")))) {
                issues.add(TeachingPlanImportIssueVo.error("文档识别", text, "docType",
                        "检测到多份教学计划，请仅保留本次要导入的一份计划，另存为单独的 .docx 文件"));
                return detected;
            }
            if (detected == null) result.titleIndex = i;
            detected = type;
            title = text;
        }
        if (detected == null) {
            throw new IllegalArgumentException("未找到教学计划标题，请在正文中写明课程教学计划、实验课程教学计划、实践训练课目教学计划或实践项目教学计划");
        }
        if (expected != null && !expected.equals(detected)) {
            issues.add(TeachingPlanImportIssueVo.error("文档识别", title, "docType",
                    "Word 标题与所选计划类型不一致，未导入。请核对计划类型和文档标题"));
        }
        return detected;
    }

    private Integer titleType(String text) {
        String title = text.replaceFirst("(?:\\([^()]*\\)|[-—]?\\d{4}年?版|模板|修订版|初稿|定稿)+$", "");
        if (title.endsWith("实验课程教学计划")) return DOC_TYPE_EXPERIMENT_COURSE;
        if (title.endsWith("实践训练课目教学计划") || title.endsWith("实践训练课目")) return DOC_TYPE_PRACTICE_SUBJECT;
        if (title.endsWith("实践项目教学计划")) return DOC_TYPE_PRACTICE_PROJECT;
        if (title.endsWith("课程教学计划")) return DOC_TYPE_COURSE;
        return null;
    }

    // ============================ table helpers ============================

    private List<List<String>> tableToGrid(XWPFTable table) {
        List<List<String>> grid = new ArrayList<>();
        List<String> lastRow = null;
        int standardColumn = -1;
        int headerWidth = 0;
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            List<XWPFTableCell> tcs = row.getTableCells();
            for (int c = 0; c < tcs.size(); c++) {
                XWPFTableCell cell = tcs.get(c);
                // 课程表首列可能跨两格，评价标准须保留多段落换行。
                boolean assessmentStandard = standardColumn >= 0
                        && c == standardColumn + (tcs.size() == headerWidth + 1 ? 1 : 0);
                String text = cell.getParagraphs().stream().map(XWPFParagraph::getText).collect(Collectors.joining("\n"));
                if (!assessmentStandard) text = norm(text);
                // 纵向合并：空且 vMerge continue → 取上行
                if (StringUtils.isBlank(text) && lastRow != null && c < lastRow.size() && isVMergeContinue(cell)) {
                    text = lastRow.get(c);
                }
                cells.add(text);
            }
            if (standardColumn < 0) {
                for (int c = 0; c < cells.size(); c++) {
                    String label = key(cells.get(c));
                    if ("评价标准".equals(label) || "评价准则".equals(label)) {
                        standardColumn = c;
                        headerWidth = cells.size();
                        break;
                    }
                }
            }
            grid.add(cells);
            lastRow = cells;
        }
        return grid;
    }

    private boolean isVMergeContinue(XWPFTableCell cell) {
        try {
            CTTcPr pr = cell.getCTTc().getTcPr();
            if (pr != null && pr.isSetVMerge()) {
                return pr.getVMerge().getVal() == null || pr.getVMerge().getVal() == STMerge.CONTINUE;
            }
        } catch (Exception ignored) {
            // ignore
        }
        return false;
    }

    private boolean cellEquals(List<List<String>> grid, int r, int c, String expect) {
        if (r >= grid.size()) {
            return false;
        }
        return expect.equals(key(cell(grid.get(r), c)));
    }

    private String cell(List<String> row, int idx) {
        String value = rawCell(row, idx).strip();
        switch (value) {
            case "……": case "...": case "…": case "从系统中自动带入": case "系统自动带入":
            case "从系统中选择": case "从设定的课程目标中选择": case "教员自主填写":
            case "从第四部分选择，可多选": case "可多选": return "";
            default: return value;
        }
    }

    private String rawCell(List<String> row, int idx) {
        if (row == null || idx < 0 || idx >= row.size()) {
            return "";
        }
        String v = row.get(idx);
        return v == null ? "" : v;
    }

    private boolean isTotal(String text) {
        String value = key(text).replace(":", "");
        return "合计".equals(value) || "总计".equals(value) || "小计".equals(value);
    }

    private boolean isAllBlank(List<String> row) {
        if (row == null) {
            return true;
        }
        for (String c : row) {
            if (StringUtils.isNotBlank(c)) {
                return false;
            }
        }
        return true;
    }

    // ============================ text / heading ============================

    private boolean isH1(String text, XWPFParagraph p) {
        if (H1.matcher(key(text)).matches()) {
            return true;
        }
        String style = p.getStyle();
        return style != null && (style.contains("Heading1") || style.contains("1"))
                && text.length() < 40 && text.contains("、");
    }

    private boolean isH2(String text, XWPFParagraph p) {
        if (H2_PAREN.matcher(key(text)).matches()) {
            return true;
        }
        String style = p.getStyle();
        return style != null && (style.contains("Heading2") || "2".equals(style));
    }

    private boolean isObjectiveAssessmentSubSection(String section, String subSection) {
        return section != null && section.contains("考核评价")
                && subSection != null && (subSection.contains("课程目标达成") || subSection.contains("目标达成"));
    }

    /**
     * 第四节/实验课任务背景/实践训练课目训练目的/第八节（二）课程目标达成考核评价设计下、
     * 非 H1 的短段落（或 h3）视作培养方案小标题（导出写 schemeName（version））。
     */
    private boolean isSchemeSubtitle(String section, String subSection, String text, XWPFParagraph p) {
        boolean inObjectiveAssessment = isObjectiveAssessmentSubSection(section, subSection);
        if (section == null || (!section.contains("目标与支撑毕业要求") && !section.contains("任务背景")
                && !section.contains("训练目的") && !inObjectiveAssessment)) {
            return false;
        }
        if (isH1(text, p) || H2_PAREN.matcher(key(text)).matches()) {
            return false;
        }
        if (inObjectiveAssessment && isH3(p)) {
            return true;
        }
        // 含句读的段落视为正文说明，避免污染方案小标题导致整组目标被跳过
        if (text.contains("。") || text.contains("；") || text.contains("！") || text.contains("？")) {
            return false;
        }
        return text.length() > 0 && text.length() <= 80 && !text.startsWith("说明");
    }

    private boolean isH3(XWPFParagraph p) {
        String style = p.getStyle();
        return style != null && (style.contains("Heading3") || "3".equals(style));
    }

    private String norm(String s) {
        if (s == null) {
            return "";
        }
        return s.replace(' ', ' ').replaceAll("[\\r\\n]+", "\n").trim();
    }

    private String mapSectionCode(String title, int fallbackIdx) {
        if (StringUtils.isBlank(title)) {
            return "section_" + fallbackIdx;
        }
        String t = title.trim();
        for (Map.Entry<String, String> e : SECTION_TITLE_TO_CODE.entrySet()) {
            if (t.contains(e.getKey())) {
                return e.getValue();
            }
        }
        return "section_" + fallbackIdx;
    }

    private int indexOfColon(String s) {
        int i = s.indexOf('：');
        if (i < 0) {
            i = s.indexOf(':');
        }
        return i;
    }

    /** 仅接受一个数值，避免将「2+2」「理论2，实践4」拼成 22、24。 */
    private BigDecimal parseNumber(String raw, boolean ratio, String section, int row, ParseResult result) {
        if (StringUtils.isBlank(raw)) return null;
        String text = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim();
        if ("-".equals(text) || "—".equals(text) || "/".equals(text) || text.matches("[Xx]+|[.]{3,}|可多选")) return null;
        boolean percent = ratio && text.endsWith("%");
        String number = ratio ? StringUtils.removeEnd(text, "%").trim()
                : text.replaceFirst("(学时|课时|小时)$", "").trim();
        if (NUMBER.matcher(number).matches()) {
            BigDecimal value = new BigDecimal(number);
            if (percent) {
                value = value.movePointLeft(2);
            } else if (ratio && value.compareTo(BigDecimal.ONE) > 0 && value.compareTo(BigDecimal.valueOf(100)) <= 0) {
                result.issues.add(TeachingPlanImportIssueVo.warn(section, "第" + (row + 1) + "行", "weight",
                        "权重「" + number + "」按 " + number + "% 解析，请核对"));
                value = value.movePointLeft(2);
            }
            if (value.signum() >= 0 && (!ratio || value.compareTo(BigDecimal.ONE) <= 0)) return value;
        }
        result.issues.add(TeachingPlanImportIssueVo.error(section, "第" + (row + 1) + "行",
                ratio ? "weight" : "hours", "无法识别「" + StringUtils.abbreviate(raw, 40) + "」，"
                + (ratio ? "请填写 0 到 1 的小数或百分比，例如 0.3、30%" : "请填写单个非负学时，例如 2、2.5 学时")));
        return null;
    }

    private Integer parseInt(String s) {
        if (StringUtils.isBlank(s)) {
            return null;
        }
        try {
            Matcher m = Pattern.compile("(\\d+)").matcher(s);
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
        } catch (Exception ignored) {
            // ignore
        }
        return null;
    }

    private String reverseDict(String label, String dictType, ParseContext ctx) {
        if (StringUtils.isBlank(label) || ctx == null || ctx.dictLabelToValue == null) {
            return label;
        }
        String key = dictType + "#" + label.trim();
        String v = ctx.dictLabelToValue.get(key);
        return StringUtils.isNotBlank(v) ? v : label;
    }

    private String reverseDictMulti(String labels, String dictType, ParseContext ctx,
                                    ParseResult result, String section) {
        if (StringUtils.isBlank(labels)) {
            return labels;
        }
        List<String> dictLabelList = dictLabels(ctx, dictType);
        // 1) 按完整字典标签长度降序，优先贪心匹配含顿号/逗号的复合字典标签（如「讲授式、研讨式、翻转课堂等理论教学方法」）
        List<String> sortedLabels = dictLabelList.stream()
                .filter(StringUtils::isNotBlank)
                .distinct()
                .sorted((a, b) -> Integer.compare(b.length(), a.length()))
                .collect(Collectors.toList());
        // 2) 前端 expandDelimitedDictionaryOptions 会把含分隔符的复合字典标签拆分后以子项文本存库，
        //    识别合法拆分子项与已有字典编码，避免把系统内合法选项误报为未匹配 WARN。
        Set<String> expandedSubTokens = new HashSet<>();
        for (String dl : sortedLabels) {
            String[] subs = dl.split("[、,，;；\\r\\n]");
            if (subs.length > 1) {
                for (String sub : subs) {
                    if (StringUtils.isNotBlank(sub)) {
                        String trimmedSub = sub.trim();
                        expandedSubTokens.add(trimmedSub);
                        // 兼容末项带「等...」尾巴的复合字典（如「雨课堂等教育信息化手段等」→「雨课堂」）
                        int etcIdx = trimmedSub.indexOf('等');
                        if (etcIdx >= 2) {
                            expandedSubTokens.add(trimmedSub.substring(0, etcIdx).trim());
                        }
                    }
                }
            }
        }
        Set<String> dictValues = dictValues(ctx, dictType);
        List<String> out = new ArrayList<>();
        String remaining = labels.trim();
        while (!remaining.isEmpty()) {
            remaining = remaining.replaceFirst("^[、,，;；\\r\\n\\s]+", "");
            if (remaining.isEmpty()) {
                break;
            }
            String matchedFullLabel = null;
            for (String candidate : sortedLabels) {
                if (remaining.startsWith(candidate)) {
                    int end = candidate.length();
                    if (end == remaining.length() || isDictDelimiter(remaining.charAt(end))) {
                        matchedFullLabel = candidate;
                        break;
                    }
                }
            }
            if (matchedFullLabel != null) {
                out.add(reverseDict(matchedFullLabel, dictType, ctx));
                remaining = remaining.substring(matchedFullLabel.length());
                continue;
            }
            int delimIdx = indexOfDictDelimiter(remaining);
            String token = (delimIdx < 0 ? remaining : remaining.substring(0, delimIdx)).trim();
            remaining = delimIdx < 0 ? "" : remaining.substring(delimIdx + 1);
            if (token.isEmpty()) {
                continue;
            }
            String code = reverseDict(token, dictType, ctx);
            if (!code.equals(token) || (ctx != null && ctx.dictLabelToValue != null
                    && ctx.dictLabelToValue.containsKey(dictType + "#" + token))) {
                out.add(code);
            } else if (expandedSubTokens.contains(token) || dictValues.contains(token)) {
                out.add(token);
            } else {
                if (ctx != null && ctx.dictLabelToValue != null) {
                    result.issues.add(TeachingPlanImportIssueVo.warn(section, token, dictType,
                            "字典「" + dictType + "」中无标签「" + token + "」" + candidateContext(dictLabelList)
                                    + "；已保留原文（导出仍可原样显示，但无法按字典统计/过滤）。请先在字典维护中新增该标签，或改用已有标签"));
                }
                out.add(token);
            }
        }
        return String.join("、", out);
    }

    private boolean isDictDelimiter(char ch) {
        return ch == '、' || ch == ',' || ch == '，' || ch == ';' || ch == '；' || ch == '\r' || ch == '\n';
    }

    private int indexOfDictDelimiter(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (isDictDelimiter(s.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private Set<String> dictValues(ParseContext ctx, String dictType) {
        Set<String> values = new HashSet<>();
        if (ctx == null || ctx.dictLabelToValue == null) {
            return values;
        }
        String prefix = dictType + "#";
        for (Map.Entry<String, String> entry : ctx.dictLabelToValue.entrySet()) {
            if (entry.getKey() != null && entry.getKey().startsWith(prefix) && StringUtils.isNotBlank(entry.getValue())) {
                values.add(entry.getValue().trim());
            }
        }
        return values;
    }

    /** 指定字典类型下的全部标签（按导入时预填的 label→value 索引取）。 */
    private List<String> dictLabels(ParseContext ctx, String dictType) {
        List<String> labels = new ArrayList<>();
        if (ctx == null || ctx.dictLabelToValue == null) {
            return labels;
        }
        String prefix = dictType + "#";
        for (String key : ctx.dictLabelToValue.keySet()) {
            if (key != null && key.startsWith(prefix)) {
                labels.add(key.substring(prefix.length()));
            }
        }
        return labels;
    }

    /** 候选集概况：共 N 条候选，附前 3 个示例，供导入问题说明使用。 */
    private String candidateContext(List<String> names) {
        if (names == null || names.isEmpty()) {
            return "（当前候选集为空，请先在系统中维护对应数据后再导入）";
        }
        List<String> sample = names.stream().distinct()
                .filter(StringUtils::isNotBlank).limit(3).collect(Collectors.toList());
        return "（候选共 " + names.size() + " 条，如：" + String.join("、", sample) + "）";
    }

    /**
     * 供 Service 预填：把字典 list 转成 label→value 键 {@code type#label}。
     */
    public static void putDict(Map<String, String> map, String type, String label, String value) {
        if (map == null || StringUtils.isBlank(type) || StringUtils.isBlank(label)) {
            return;
        }
        map.putIfAbsent(type + "#" + label.trim(), value);
    }
}
