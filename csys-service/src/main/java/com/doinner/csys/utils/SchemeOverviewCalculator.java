package com.doinner.csys.utils;

import com.doinner.csys.domain.Course;
import com.doinner.csys.domain.CourseRefGraduation;
import com.doinner.csys.domain.CourseSchedule;
import com.doinner.csys.domain.StandardGraduation;
import com.doinner.csys.domain.vo.DirectionVo;
import com.doinner.csys.domain.vo.KnowledgeCheckLogVo;
import com.doinner.csys.domain.vo.TrainingSchemeVo;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 培养方案首页概况、支撑度双图及分专业/方向知识点查重的统一计算工具。
 */
public final class SchemeOverviewCalculator {
    private SchemeOverviewCalculator() {
    }

    public static final class ScopeKey {
        private final Long subMajorId;
        private final Long directionId;

        public ScopeKey(Long subMajorId, Long directionId) {
            this.subMajorId = subMajorId;
            this.directionId = directionId;
        }

        public Long getSubMajorId() {
            return subMajorId;
        }

        public Long getDirectionId() {
            return directionId;
        }
    }

    public static final class SupportMetrics {
        private final int graduationCoverageNumerator;
        private final int graduationCoverageDenominator;
        private final int requiredSupportNumerator;
        private final int requiredSupportDenominator;

        public SupportMetrics(int graduationCoverageNumerator, int graduationCoverageDenominator,
                              int requiredSupportNumerator, int requiredSupportDenominator) {
            this.graduationCoverageNumerator = graduationCoverageNumerator;
            this.graduationCoverageDenominator = graduationCoverageDenominator;
            this.requiredSupportNumerator = requiredSupportNumerator;
            this.requiredSupportDenominator = requiredSupportDenominator;
        }

        public int getGraduationCoverageNumerator() {
            return graduationCoverageNumerator;
        }

        public int getGraduationCoverageDenominator() {
            return graduationCoverageDenominator;
        }

        public int getRequiredSupportNumerator() {
            return requiredSupportNumerator;
        }

        public int getRequiredSupportDenominator() {
            return requiredSupportDenominator;
        }
    }

    /**
     * 解析培养方案下的统计/查重作用域列表：
     * 专业下配置了专业方向时按专业方向展开，否则保持专业维度；未配置专业时返回方案整体作用域。
     */
    public static List<ScopeKey> resolveSchemeScopes(TrainingSchemeVo scheme) {
        if (scheme == null) {
            return Collections.singletonList(new ScopeKey(null, null));
        }
        List<Long> subMajorIds = scheme.getSubMajorIds() == null ? Collections.emptyList()
                : scheme.getSubMajorIds().stream().filter(Objects::nonNull).distinct().collect(Collectors.toList());
        List<DirectionVo> directions = scheme.getDirectionList() == null ? Collections.emptyList()
                : scheme.getDirectionList().stream().filter(d -> d != null && d.getId() != null).collect(Collectors.toList());

        List<ScopeKey> scopes = new ArrayList<>();
        if (!subMajorIds.isEmpty()) {
            for (Long subMajorId : subMajorIds) {
                List<DirectionVo> childDirections = directions.stream()
                        .filter(d -> Objects.equals(d.getParentId(), subMajorId))
                        .collect(Collectors.toList());
                if (!childDirections.isEmpty()) {
                    for (DirectionVo direction : childDirections) {
                        scopes.add(new ScopeKey(subMajorId, direction.getId()));
                    }
                } else {
                    scopes.add(new ScopeKey(subMajorId, null));
                }
            }
        } else if (!directions.isEmpty()) {
            for (DirectionVo direction : directions) {
                scopes.add(new ScopeKey(direction.getParentId(), direction.getId()));
            }
        } else {
            scopes.add(new ScopeKey(null, null));
        }
        return scopes;
    }

    /**
     * 按专业/专业方向过滤培养方案课程，复用教学执行计划与导出一致的 CourseInvocationScope 规则。
     */
    public static <T extends Course> List<T> filterCoursesForScope(List<T> courses, TrainingSchemeVo scheme,
                                                                   Long subMajorId, Long directionId) {
        if (courses == null || courses.isEmpty()) {
            return Collections.emptyList();
        }
        Long majorId = scheme == null ? null : scheme.getMajorId();
        if (subMajorId != null || directionId != null) {
            return CourseInvocationScope.forDirection(courses, subMajorId, directionId, majorId);
        }
        List<Long> directionIds = scheme == null ? null : scheme.getDirectionIds();
        return CourseInvocationScope.forSchemeDirections(courses, directionIds);
    }

    /**
     * 仅提取毕业要求树中的叶子节点 ID（没有任何子节点以它为 parentId 的节点）。
     */
    public static Set<Long> collectLeafGraduationIds(List<StandardGraduation> graduations) {
        if (graduations == null || graduations.isEmpty()) {
            return Collections.emptySet();
        }
        Set<Long> parentIds = new HashSet<>();
        for (StandardGraduation item : graduations) {
            if (item != null && item.getParentId() != null) {
                parentIds.add(item.getParentId());
            }
        }
        Set<Long> leaves = new LinkedHashSet<>();
        for (StandardGraduation item : graduations) {
            if (item != null && item.getId() != null && !parentIds.contains(item.getId())) {
                leaves.add(item.getId());
            }
        }
        return leaves;
    }

    /**
     * 判断是否为必修课程（排除训练课目 type=2 和实践项目 type=4，按 courseAttr="1" 判定必修）。
     */
    public static boolean isRequiredCourse(Course course) {
        if (course == null) {
            return false;
        }
        String type = course.getType();
        if ("2".equals(type) || "4".equals(type)) {
            return false;
        }
        return "1".equals(course.getCourseAttr());
    }

    /**
     * 计算培养方案支撑度双图指标：
     * 1. 毕业要求覆盖率 = 被绑定的毕业要求叶子数 / 总毕业要求叶子数
     * 2. 毕业要求支撑度 = 已绑定毕业要求的必修课程数 / 总必修课程数
     */
    public static SupportMetrics computeSupportMetrics(List<StandardGraduation> graduations,
                                                       List<? extends Course> scopedCourses,
                                                       List<CourseRefGraduation> bindings) {
        Set<Long> leafGraduationIds = collectLeafGraduationIds(graduations);
        Set<Long> scopedCourseIds = new HashSet<>();
        Set<Long> requiredCourseIds = new HashSet<>();
        if (scopedCourses != null) {
            for (Course course : scopedCourses) {
                if (course == null || course.getId() == null) continue;
                scopedCourseIds.add(course.getId());
                if (isRequiredCourse(course)) {
                    requiredCourseIds.add(course.getId());
                }
            }
        }

        Set<Long> coveredLeafGraduationIds = new HashSet<>();
        Set<Long> supportedRequiredCourseIds = new HashSet<>();
        if (bindings != null) {
            for (CourseRefGraduation ref : bindings) {
                if (ref == null || ref.getCourseId() == null || ref.getGraduationId() == null) continue;
                if (!scopedCourseIds.contains(ref.getCourseId())) continue;
                boolean isSchemeLeaf = leafGraduationIds.contains(ref.getGraduationId());
                if (isSchemeLeaf) {
                    coveredLeafGraduationIds.add(ref.getGraduationId());
                }
                if (requiredCourseIds.contains(ref.getCourseId())
                        && (leafGraduationIds.isEmpty() || isSchemeLeaf)) {
                    supportedRequiredCourseIds.add(ref.getCourseId());
                }
            }
        }

        return new SupportMetrics(
                coveredLeafGraduationIds.size(),
                leafGraduationIds.size(),
                supportedRequiredCourseIds.size(),
                requiredCourseIds.size()
        );
    }

    /**
     * 按专业/专业方向分组构造去重后的课程两两查重对：
     * 仅对同一专业/方向内的课程两两组合，避免跨方向误查重，同时合并去重避免公共课重复计算。
     */
    public static List<KnowledgeCheckLogVo> buildScopedCheckPairs(List<List<Long>> scopedCourseGroups,
                                                                  Set<Long> validCourseIds) {
        if (scopedCourseGroups == null || scopedCourseGroups.isEmpty() || validCourseIds == null || validCourseIds.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> seenPairs = new LinkedHashSet<>();
        List<KnowledgeCheckLogVo> pairs = new ArrayList<>();
        for (List<Long> group : scopedCourseGroups) {
            if (group == null || group.size() < 2) continue;
            List<Long> sorted = group.stream()
                    .filter(Objects::nonNull)
                    .filter(validCourseIds::contains)
                    .distinct()
                    .sorted()
                    .collect(Collectors.toList());
            for (int i = 0; i < sorted.size(); i++) {
                for (int j = i + 1; j < sorted.size(); j++) {
                    Long left = sorted.get(i);
                    Long right = sorted.get(j);
                    String key = left + ":" + right;
                    if (seenPairs.add(key)) {
                        pairs.add(new KnowledgeCheckLogVo(left, right));
                    }
                }
            }
        }
        return pairs;
    }

    /**
     * 与前端编辑课程一致的学分取整规则：小数部分等于 0.5 保留 .5，大于 0.5 进 1，小于 0.5 舍去，结果仅含整数或 xx.5。
     */
    public static double roundCourseCredit(double value) {
        if (!Double.isFinite(value) || value <= 0) {
            return 0.0;
        }
        double whole = Math.floor(value);
        double fraction = Math.round((value - whole) * 100000000.0) / 100000000.0;
        if (fraction == 0.5) {
            return whole + 0.5;
        }
        return fraction > 0.5 ? whole + 1.0 : whole;
    }

    /**
     * 按编辑课程（训练课目/实践项目）学分规则计算单门学分：
     * 优先按 courseScheduleList（周按 1 分/周，学时按 16 学时/分）汇总后取整；
     * 无明细时优先对已有 credit 按相同规则取整，再兜底按顶层 timeWeek/unit 折算。
     */
    public static double resolvePracticalCourseCredit(Course course) {
        if (course == null) {
            return 0.0;
        }
        List<CourseSchedule> details = course.getCourseScheduleList();
        if (details != null && !details.isEmpty()) {
            double raw = 0.0;
            boolean hasDuration = false;
            for (CourseSchedule detail : details) {
                if (detail == null || detail.getTimeWeek() == null) continue;
                if ("1".equals(detail.getUnit())) {
                    hasDuration = true;
                    raw += detail.getTimeWeek();
                } else if ("2".equals(detail.getUnit())) {
                    hasDuration = true;
                    raw += detail.getTimeWeek() / 16.0;
                }
            }
            if (hasDuration) {
                return roundCourseCredit(raw);
            }
        }
        if (course.getCredit() != null) {
            return roundCourseCredit(course.getCredit());
        }
        if (course.getTimeWeek() != null) {
            if ("1".equals(course.getUnit())) {
                return roundCourseCredit(course.getTimeWeek());
            }
            if ("2".equals(course.getUnit())) {
                return roundCourseCredit(course.getTimeWeek() / 16.0);
            }
        }
        return 0.0;
    }
}
