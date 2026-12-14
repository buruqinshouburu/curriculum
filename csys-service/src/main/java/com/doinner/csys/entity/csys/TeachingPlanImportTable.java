package com.doinner.csys.entity.csys;

import com.doinner.csys.domain.vo.TeachingPlanImportIssueVo;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 按表头匹配单行表格，保留原文和 Word 书签对应的物理行列。 */
final class TeachingPlanImportTable {
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}\\u200B\\uFEFF]+");
    final int offset;
    final List<List<String>> rows;
    final List<String> labels;
    final String location;
    private final List<TeachingPlanImportIssueVo> issues;

    TeachingPlanImportTable(List<List<String>> grid, String location, List<TeachingPlanImportIssueVo> issues) {
        this.location = location;
        this.issues = issues;
        int first = 0;
        while (first < grid.size() && grid.get(first).stream().allMatch(v -> key(v).isEmpty())) first++;
        // 允许单格合并标题，不跨过标签-内容表的第一行。
        if (first + 1 < grid.size() && grid.get(first).size() == 1 && grid.get(first + 1).size() > 1) first++;
        offset = first;
        rows = grid.subList(first, grid.size());
        labels = rows.isEmpty() ? Collections.emptyList() : labels(rows.get(0));
        // 分页时手动复制的表头不能当作数据。留空占位，避免目标书签错位。
        if (labels.size() >= 2) {
            for (int i = 1; i < rows.size(); i++) {
                if (rows.get(i).size() == labels.size() && labels.equals(labels(rows.get(i)))) {
                    rows.set(i, Collections.emptyList());
                }
            }
        }
    }

    static String key(String text) {
        return text == null ? "" : SPACES.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("");
    }

    private static List<String> labels(List<String> row) {
        return row.stream().map(TeachingPlanImportTable::label).collect(Collectors.toList());
    }

    private static String label(String raw) {
        String value = key(raw).replaceFirst(":$", "");
        switch (value) {
            case "教师姓名": return "教员姓名";
            case "教师职称": case "专业技术职称": return "职称";
            case "分工": case "承担任务": return "职责";
            case "授课内容": return "主讲内容";
            case "专题名称": return "专题";
            case "学时安排": case "学时数": case "课时": case "学时(小时)": return "学时";
            case "模块名称": return "模块";
            case "支撑的毕业要求": case "支撑毕业要求观测点": case "支撑的毕业要求观测点": return "支撑毕业要求";
            case "课程目标类型": return "目标类型";
            case "课程目标内容": return "目标内容";
            case "任务背景描述": return "任务背景";
            case "考核评价项内容": return "考核评价内容";
            case "权重(总和=1)": case "权重(%)": case "占比": return "权重";
            case "成绩评定": return "评定机制";
            case "条件要求": case "具体要求": return "有关要求";
            case "教材类型": return "教材性质";
            case "作者": return "第一作者";
            case "出版(颁发)单位": case "出版社": return "出版单位";
            case "出版(颁发)时间": case "出版日期": return "出版时间";
            case "ISBN号(统一书号)": case "ISBN号": case "isbn": return "ISBN";
            default: return value;
        }
    }

    /** 可选列缺失时留空，不借用相邻列。 */
    List<List<String>> project(String required, String... fields) {
        int[] indices = new int[fields.length];
        for (int i = 0; i < fields.length; i++) {
            String field = fields[i];
            int column = labels.indexOf(field);
            if (column != labels.lastIndexOf(field) || (column < 0 && required.equals(field))) {
                issues.add(TeachingPlanImportIssueVo.error(location, "第" + (offset + 1) + "行", "header",
                        (column < 0 ? "缺少" : "存在重复的") + "「" + field + "」列，请核对表头后重新导入"));
                return Collections.emptyList();
            }
            indices[i] = column;
        }
        List<List<String>> projected = new ArrayList<>();
        projected.add(labels);
        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            List<String> values = new ArrayList<>(fields.length);
            for (int col : indices) values.add(col < 0 || col >= row.size() ? "" : row.get(col));
            projected.add(values);
        }
        return projected;
    }
}
