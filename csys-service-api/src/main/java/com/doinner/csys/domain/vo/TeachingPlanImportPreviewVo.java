package com.doinner.csys.domain.vo;

import java.util.List;
import java.util.Map;

/** Word 预检只统计解析结果，不代表实际写入或关联成功的条数。 */
public class TeachingPlanImportPreviewVo {
    private final Long existingPlanId;
    private final boolean canImport;
    private final Map<String, Integer> recognizedCounts;
    private final List<TeachingPlanImportIssueVo> issues;

    public TeachingPlanImportPreviewVo(Long existingPlanId, boolean canImport,
                                       Map<String, Integer> recognizedCounts, List<TeachingPlanImportIssueVo> issues) {
        this.existingPlanId = existingPlanId;
        this.canImport = canImport;
        this.recognizedCounts = recognizedCounts;
        this.issues = issues;
    }

    public Long getExistingPlanId() {
        return existingPlanId;
    }

    public boolean isCanImport() {
        return canImport;
    }

    public Map<String, Integer> getRecognizedCounts() {
        return recognizedCounts;
    }

    public List<TeachingPlanImportIssueVo> getIssues() {
        return issues;
    }
}
