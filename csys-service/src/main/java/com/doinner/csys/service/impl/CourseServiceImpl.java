package com.doinner.csys.service.impl;

import com.doinner.common.core.domain.Message;
import com.doinner.common.core.utils.PageUtils;
import com.doinner.csys.constant.CourseConstant;
import com.doinner.csys.dao.*;
import com.doinner.csys.domain.Course;
import com.doinner.csys.domain.CourseSchedule;
import com.doinner.csys.domain.CourseInvokeDeleteLog;
import com.doinner.csys.domain.CourseRefGraduation;
import com.doinner.csys.domain.StandardGraduation;
import com.doinner.csys.domain.StandardMajor;
import com.doinner.csys.domain.TrainingSchemeCourseSchedule;
import com.doinner.csys.domain.TrainingSchemeRefCourse;
import com.doinner.csys.domain.vo.*;
import com.doinner.csys.entity.csys.model.CourseChooseStatusModel;
import com.doinner.csys.entity.csys.model.DictContent;
import com.doinner.csys.entity.csys.po.CourseRefKnowledgeUnit;
import com.doinner.csys.io.service.ExportService;
import com.doinner.csys.service.CourseService;
import com.doinner.csys.service.CourseMajorSelectionService;
import com.doinner.csys.service.TrainingService;
import com.doinner.csys.utils.UserUtils;
import com.doinner.csys.utils.CourseInvocationScope;
import com.doinner.csys.permission.CoursePermission;
import com.doinner.csys.permission.CoursePermissionService;
import com.doinner.kg.domain.Dictionary;
import com.doinner.kg.service.RemoteKgService;
import com.doinner.common.security.utils.SecurityUtils;
import com.doinner.system.domain.view.LoginUser;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class CourseServiceImpl implements CourseService {
    @Resource
    private CourseMajorSelectionService courseMajorSelectionService;
    @javax.annotation.Resource
    private CoursePermissionService coursePermissions;

    @Resource
    protected CourseMapper courseMapper;
    @Resource
    private CourseScheduleMapper courseScheduleMapper;
    @Resource
    private CourseKnowledgeUnitMapper courseknowledgeUnitMapper;
    @Resource
    private CourseKnowledgePointMapper courseknowledgePointMapper;
    @Resource
    private CourseRefKnowledgeUnitMapper courseRefKnowledgeUnitMapper;
    @Resource
    private TrainingSchemeCourseScheduleMapper trainingSchemeCourseScheduleMapper;
    @Resource
    private TrainingSchemeRefCourseMapper trainingSchemeRefCourseMapper;
    @Resource
    private TrainingSchemeMapper trainingSchemeMapper;
    @Resource
    private TrainingService trainingService;
    @Resource
    private CourseRefGraduationMapper courseRefGraduationMapper;
    @Resource
    private SchemeCourseRefGraduationMapper schemeCourseRefGraduationMapper;
    @Resource
    private RemoteKgService remoteKgService;
    @Resource
    private StandardGraduationMapper standardGraduationMapper;

    @Resource
    private StandardMajorMapper standardMajorMapper;

    @Resource
    private CourseInvokeDeleteLogMapper courseInvokeDeleteLogMapper;

    @Resource
    private ExportService exportService;

    @Override
    @Transactional
    @CoursePermission(value = "#p0", sourceCoursesOnly = true, sourceDelete = true)
    public void removeStorageCourse(List<Long> ids) {
        List<Course> courses = courseMapper.selectCoursesByIds(ids);
        for (Course course : courses) {

            //检查课程是否被调用
            List<Course> courseList=courseMapper.selectCourseBySourceId(course.getId());
            if(ObjectUtils.isNotEmpty(courseList)){
                throw new RuntimeException(invokedCourseDeletionMessage(course, courseList));
            }
        }
        //删除关联知识单元知识点
        List<CourseRefKnowledgeUnit> courseRefKnowledgeUnits = courseRefKnowledgeUnitMapper.selectByCourseIds(ids);
        List<Long> unitIds = courseRefKnowledgeUnits.stream().map(c -> c.getCourseUnitId()).collect(Collectors.toList());
        courseRefKnowledgeUnitMapper.deleteByCourseIds(ids);
        List<Long> orphanIds = coursePermissions.unreferencedKnowledgeUnits(unitIds);
        if (!orphanIds.isEmpty()) {
            courseknowledgePointMapper.deleteByUnitIds(orphanIds);
            courseknowledgeUnitMapper.deleteByIds(orphanIds);
        }
        courseMapper.deleteCourseByIds(ids);
    }

    private String invokedCourseDeletionMessage(Course course, List<Course> invokedCourses) {
        List<Long> invokedIds = invokedCourses.stream().map(Course::getId).collect(Collectors.toList());
        List<Long> schemeIds = trainingSchemeRefCourseMapper.selectByCourseIds(invokedIds).stream()
                .map(TrainingSchemeRefCourse::getSchemeId).filter(Objects::nonNull).distinct().sorted()
                .collect(Collectors.toList());
        Map<Long, TrainingSchemeVo> schemes = schemeIds.isEmpty() ? Collections.emptyMap()
                : trainingSchemeMapper.selectTrainingSchemeByIds(schemeIds).stream()
                .collect(Collectors.toMap(TrainingSchemeVo::getId, scheme -> scheme));
        String references = schemeIds.isEmpty() ? "未关联培养方案" : "引用培养方案：" + schemeIds.stream()
                .map(id -> {
                    TrainingSchemeVo scheme = schemes.get(id);
                    String name = scheme == null ? null : StringUtils.defaultIfBlank(scheme.getProgramName(), scheme.getName());
                    return StringUtils.defaultIfBlank(name, "名称不可用") + "（ID：" + id + "）";
                }).collect(Collectors.joining("、"));
        return "课程“" + course.getName() + "”（ID：" + course.getId() + "）已被调用，不能删除。"
                + references + "；调用课程ID：" + invokedIds.stream().map(String::valueOf).collect(Collectors.joining("、"))
                + "。请先移除调用课程后重试。";
    }

    @Override
    @Transactional
    public void removeInvokeCourse(List<Long> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return;
        }
        List<Course> courses = courseMapper.selectCoursesByIds(ids);
        //记录调用课程删除日志，便于追溯调用课程被删除的问题
        recordInvokeCourseDeleteLog(courses);
        //删除关联知识单元、毕业要求、课程排课安排
        courseRefKnowledgeUnitMapper.deleteByCourseIds(ids);
        if (courseRefGraduationMapper != null) {
            courseRefGraduationMapper.deleteCourseRefGraduationByCourseIds(ids.toArray(new Long[0]));
        }
        if (courseScheduleMapper != null) {
            courseScheduleMapper.deleteByCourseIds(ids);
        }
        if (schemeCourseRefGraduationMapper != null) {
            schemeCourseRefGraduationMapper.deleteByQuoteCourseIds(ids);
        }
        //删除课程关联培养方案以及课表
        trainingSchemeCourseScheduleMapper.deleteByCourseIds(ids);
        trainingSchemeRefCourseMapper.deleteTrainingSchemeRefCourseByCourseIds(ids);
        //删除课程
        courseMapper.removeCourseByIds(ids);
    }

    /**
     * 记录调用课程删除日志。
     * 同一次删除操作共用一个 deleteBatchId，便于按批次回溯。
     *
     * @param courses 本次被删除的调用课程集合
     */
    private void recordInvokeCourseDeleteLog(List<Course> courses) {
        if (CollectionUtils.isEmpty(courses)) {
            return;
        }
        //按课程id反查所属培养方案，建立 courseId -> schemeId 映射
        List<Long> courseIds = courses.stream().map(Course::getId).collect(Collectors.toList());
        List<TrainingSchemeRefCourse> refCourses = trainingSchemeRefCourseMapper.selectByCourseIds(courseIds);
        Map<Long, Long> courseIdToSchemeIdMap = new HashMap<>();
        if (CollectionUtils.isNotEmpty(refCourses)) {
            for (TrainingSchemeRefCourse refCourse : refCourses) {
                courseIdToSchemeIdMap.put(refCourse.getCourseId(), refCourse.getSchemeId());
            }
        }
        String operator = currentOperator();
        LocalDateTime operationTime = LocalDateTime.now();
        String deleteBatchId = UUID.randomUUID().toString().replace("-", "");
        List<CourseInvokeDeleteLog> logs = new ArrayList<>();
        for (Course course : courses) {
            CourseInvokeDeleteLog log = new CourseInvokeDeleteLog();
            log.setDeleteBatchId(deleteBatchId);
            log.setCourseId(course.getId());
            log.setCourseName(course.getName());
            log.setCourseCode(course.getCode());
            log.setSourceId(course.getSourceId());
            log.setSchemeId(courseIdToSchemeIdMap.get(course.getId()));
            log.setTemplateType(course.getTemplateType());
            log.setMajorId(course.getMajorId());
            log.setCategoryId(course.getCategoryId());
            log.setVersion(course.getVersion());
            log.setOperator(operator);
            log.setOperationTime(operationTime);
            log.setRemark("删除调用课程");
            logs.add(log);
        }
        courseInvokeDeleteLogMapper.insertBatch(logs);
    }

    /**
     * 获取当前操作人用户名，与 UserUtils 中的取值逻辑保持一致。
     */
    private String currentOperator() {
        try {
            String userName = SecurityUtils.getUsername();
            if (StringUtils.isBlank(userName)) {
                LoginUser loginUser = SecurityUtils.getLoginUser();
                if (loginUser != null && StringUtils.isNotBlank(loginUser.getUsername())) {
                    userName = loginUser.getUsername();
                }
            }
            return userName;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    @Transactional
    public void disableCourse(Long courseId) {
        courseMapper.updateEnableFlag(courseId, CourseConstant.COURSE_ENABLE_FLAG_DISABLE);
    }

    @Override
    @Transactional
    public void startCourse(Long courseId) {
        courseMapper.updateEnableFlag(courseId,CourseConstant.COURSE_ENABLE_FLAG_START);
    }

    @Override
    @Transactional
    public Message courseInvoke(CourseTemplateVo courseTemplateVo) {
        coursePermissions.lockKnowledgeSources(courseTemplateVo.getIds());
        TrainingSchemeVo trainingSchemeVo = trainingSchemeMapper.selectTrainingSchemeById(courseTemplateVo.getTrainingSchemeId());
        if (courseTemplateVo.getDirectionId() != null) {
            courseMajorSelectionService.validateDirection(trainingSchemeVo, courseTemplateVo.getSubMajorId(), courseTemplateVo.getDirectionId());
            if (courseTemplateVo.getMajorId() != null && !Objects.equals(courseTemplateVo.getMajorId(), trainingSchemeVo.getMajorId())) {
                throw new com.doinner.csys.permission.CoursePermissionException(400, "专业类不属于方案");
            }
        }
        List<Course> sources = courseMapper.selectCoursesByIds(courseTemplateVo.getIds());
        //查询该培养方案是否已经调用该课程
        List<TrainingSchemeRefCourse> trainingSchemeRefCourses = trainingSchemeRefCourseMapper.selectTrainingSchemeRefCourseByTrainingSchemeVoId(courseTemplateVo.getTrainingSchemeId());
        List<Long> hasInvokeCourseIds = trainingSchemeRefCourses.stream().map(t -> t.getCourseId()).collect(Collectors.toList());
        List<Long> quoteCourseIds=courseTemplateVo.getIds();
        if(ObjectUtils.isNotEmpty(hasInvokeCourseIds)){
            List<Course> hasInvokeCourses = CourseInvocationScope.forSchemeDirections(
                    courseMapper.selectCoursesByIds(hasInvokeCourseIds), trainingSchemeVo.getDirectionIds());
            //专业课程及军士任职基础/任职岗位按专业方向去重，
            //否则同一课程模块(及子模块)下同一门课只能调用一次
            quoteCourseIds = sources.stream()
                    .filter(source -> !isCourseAlreadyInvoked(source.getId(), hasInvokeCourses,
                            invocationTarget(courseTemplateVo, trainingSchemeVo, source)))
                    .map(Course::getId).collect(Collectors.toList());
            if(ObjectUtils.isEmpty(quoteCourseIds)){
                return Message.error("所选课程均已被调用");
            }
        }
        //查询未被调用的课程
        Set<Long> includedIds = new HashSet<>(quoteCourseIds);
        List<Course> quoteCourseList = sources.stream().filter(source -> includedIds.contains(source.getId())).collect(Collectors.toList());

        /**复制课程*/
        List<Course> new_courseList =new ArrayList<>();
        quoteCourseList.forEach(c -> {
            Course course = copyCourse(trainingSchemeVo, c,courseTemplateVo);
            new_courseList.add(course);
        });
        //课程批量保存
        courseMapper.insertCourseList(new_courseList);
        //新旧课程id对应 sourceId-旧ID id-新ID
        Map<Long, Long> oldIdToNewIdMap = new_courseList.stream().collect(Collectors.toMap(Course::getSourceId, Course::getId));
        /**复制知识单元关联关系*/
        List<CourseRefKnowledgeUnit> courseRefKnowledgeUnits = courseRefKnowledgeUnitMapper.selectByCourseIds(quoteCourseIds);
        if(ObjectUtils.isNotEmpty(courseRefKnowledgeUnits)){
            List<CourseRefKnowledgeUnit> new_courseRefKnowledgeUnitList = new ArrayList<>();
            for (CourseRefKnowledgeUnit courseRefKnowledgeUnit : courseRefKnowledgeUnits) {
                courseRefKnowledgeUnit.setCourseId(oldIdToNewIdMap.get(courseRefKnowledgeUnit.getCourseId()));
                new_courseRefKnowledgeUnitList.add(courseRefKnowledgeUnit);
            }
            courseRefKnowledgeUnitMapper.insertBatch(new_courseRefKnowledgeUnitList);
        }
        /**复制课程排课关联(t_csys_course_ref_schedule)，供后续 setCourseSchedule 排课取值*/
        for (Course course : new_courseList) {
            List<CourseSchedule> sourceScheduleList = course.getCourseScheduleList();
            if (CollectionUtils.isNotEmpty(sourceScheduleList)) {
                for (CourseSchedule sourceSchedule : sourceScheduleList) {
                    CourseSchedule newSchedule = new CourseSchedule();
                    BeanUtils.copyProperties(sourceSchedule, newSchedule);
                    newSchedule.setId(null);
                    newSchedule.setCourseId(course.getId());
                    courseScheduleMapper.insert(newSchedule);
                }
            }
        }
        /**创建课程与培养方案关系并排课*/
        //创建培养方案课程关联
        List<TrainingSchemeRefCourse> new_trainingSchemeRefCourses = new ArrayList<>();
        for (Course course : new_courseList) {
            TrainingSchemeRefCourse trainingSchemeRefCourse = new TrainingSchemeRefCourse();
            trainingSchemeRefCourse.setSchemeId(trainingSchemeVo.getId());
            trainingSchemeRefCourse.setCourseId(course.getId());
            new_trainingSchemeRefCourses.add(trainingSchemeRefCourse);
        }
        if (CollectionUtils.isNotEmpty(new_trainingSchemeRefCourses)) {
            trainingSchemeRefCourseMapper.insertTrainingSchemeRefCourses(new_trainingSchemeRefCourses);
        }
        //排课
        trainingService.setCourseSchedule(trainingSchemeVo,new_courseList);
        return Message.success();
    }

    /**
     * 判断源课程在当前调用范围下是否已被该培养方案调用。
     * 专业课程沿用专业方向规则；军士任职基础/任职岗位按模块、子模块和方向去重。
     * 其余课程模块按课程模块(courseModule)及子模块(courseModuleChildren)判断同一门课是否已调用。
     *
     * @param sourceCourseId           本次待调用的源课程id
     * @param invokedCourses           该培养方案下已调用的课程集合
     * @param target                  目标模块与专业调用范围
     * @return 已调用返回true，否则false
     */
    private boolean isCourseAlreadyInvoked(Long sourceCourseId, List<Course> invokedCourses, CourseTemplateVo target) {
        String targetCourseModule = target.getCourseModule();
        String targetCourseModuleChildren = target.getCourseModuleChildren();
        Long targetSubMajorId = target.getSubMajorId();
        Long targetMajorId = target.getMajorId();
        boolean professional = DictContent.MAJOR_COURSES_SCHEDULE.equals(targetCourseModule);
        boolean sergeantDirection = DictContent.MILITARY_VOCATIONAL_EDUCATION.equals(targetCourseModule)
                && (DictContent.POSITION_FOUNDATION.equals(targetCourseModuleChildren)
                || DictContent.DUTY_POSITION.equals(targetCourseModuleChildren));
        for (Course invoked : invokedCourses) {
            if (!Objects.equals(invoked.getSourceId(), sourceCourseId)) {
                continue;
            }
            boolean practical = "2".equals(invoked.getType()) || "4".equals(invoked.getType());
            if ("2".equals(invoked.getType())) {
                if (target.getLocation() == null || Objects.equals(invoked.getLocation(), target.getLocation())) return true;
                continue;
            }
            boolean directionScoped = professional || sergeantDirection || practical
                    || target.getDirectionId() != null || invoked.getDirectionId() != null;
            if ((practical && targetCourseModule == null || Objects.equals(invoked.getCourseModule(), targetCourseModule))
                    && (practical && targetCourseModuleChildren == null || Objects.equals(invoked.getCourseModuleChildren(), targetCourseModuleChildren))
                    && (target.getLocation() == null || Objects.equals(invoked.getLocation(), target.getLocation()))
                    && (target.getProgramLevel() == null || Objects.equals(invoked.getProgramLevel(), target.getProgramLevel()))
                    && (!directionScoped || (Objects.equals(invoked.getMajorId(), targetMajorId)
                    && (targetSubMajorId == null || invoked.getSubMajorId() == null
                        || Objects.equals(invoked.getSubMajorId(), targetSubMajorId))
                    && (target.getDirectionId() == null || invoked.getDirectionId() == null
                        || Objects.equals(invoked.getDirectionId(), target.getDirectionId()))))) {
                return true;
            }
        }
        return false;
    }

    @Override
    @Transactional
    public Message boundGraduation(CourseBoundGraduationVo courseBoundGraduationVo) {
        //删除现有关联
        courseRefGraduationMapper.deleteCourseRefGraduationByCourseId(courseBoundGraduationVo.getCourseId());
        if(ObjectUtils.isEmpty(courseBoundGraduationVo.getGraduationIds())){
            //解除了所有毕业要求绑定
            courseMapper.updateBindStatusById(courseBoundGraduationVo.getCourseId(),CourseConstant.COURSE_BIND_STATUS_FALSE);
            return Message.success();
        }
        //新建关系
        ArrayList<CourseRefGraduation> courseRefGraduations = new ArrayList<>();
        for (Long graduationId : courseBoundGraduationVo.getGraduationIds()) {
            CourseRefGraduation courseRefGraduation = new CourseRefGraduation();
            courseRefGraduation.setCourseId(courseBoundGraduationVo.getCourseId());
            courseRefGraduation.setGraduationId(graduationId);
            courseRefGraduations.add(courseRefGraduation);
        }
        courseRefGraduationMapper.insertCourseTargetRefGraduationList(courseRefGraduations);
        //修改课程绑定状态
        courseMapper.updateBindStatusById(courseBoundGraduationVo.getCourseId(), CourseConstant.COURSE_BIND_STATUS_TRUE);
        return Message.success();
    }

    @Override
    public List<CourseKnowledgeViewVo> viewCourseKnowledgeList(Long trainingSchemeId) {
        PageUtils.startPage();
        List<CourseKnowledgeViewVo> courseKnowledgeViewVos = courseMapper.selectCourseKnowledgeList(trainingSchemeId);
        //替换字典值
        for (CourseKnowledgeViewVo courseKnowledgeViewVo : courseKnowledgeViewVos) {
            Dictionary data = remoteKgService.getDictionary(courseKnowledgeViewVo.getCourseModelId()).getData();
            courseKnowledgeViewVo.setCourseModelName(data.getName());
        }
        return courseKnowledgeViewVos;
    }

    @Override
    public Map<String,List<Long>> courseGraduation(Long courseId) {
        List<CourseRefGraduation> courseRefGraduations = courseRefGraduationMapper.selectCourseRefGraduationByCourseId(courseId);
        HashMap<String, List<Long>> result = new HashMap<>();
        result.put("graduationIds",courseRefGraduations.stream().map(CourseRefGraduation::getGraduationId).collect(Collectors.toList()));
        return result;
    }

    @Override
    public List<StandardGraduation> viewCourseGraduation(Long courseId) {
        List<CourseRefGraduation> courseRefGraduations = courseRefGraduationMapper.selectCourseRefGraduationByCourseId(courseId);
        if (CollectionUtils.isEmpty(courseRefGraduations)) {
            return new ArrayList<>();
        }
        List<StandardGraduation> standardGraduations = standardGraduationMapper.selectStandardGraduationByIds(courseRefGraduations.stream().map(CourseRefGraduation::getGraduationId).collect(Collectors.toList()));
        return standardGraduations;
    }

    @Override
    public CourseChooseStatusModel getCourseChooseStatus(Long sourceCourseId) {
        if (sourceCourseId == null) {
            return null;
        }
        List<CourseChooseStatusModel> models = exportService.buildCourseChooseStatusModels(Collections.singletonList(sourceCourseId));
        return ObjectUtils.isEmpty(models) ? null : models.get(0);
    }

    @Override
    public int getInvokedCourseCount(Long sourceCourseId) {
        if (sourceCourseId == null) {
            return 0;
        }
        List<Course> copies = courseMapper.selectCourseBySourceId(sourceCourseId);
        return ObjectUtils.isEmpty(copies) ? 0 : copies.size();
    }

    @NotNull
    private Course copyCourse(TrainingSchemeVo trainingSchemeVo, Course c, CourseTemplateVo courseTemplateVo) {
        courseTemplateVo = invocationTarget(courseTemplateVo, trainingSchemeVo, c);
        Course course = new Course();
        BeanUtils.copyProperties(c, course);
        course.setDirectionId(courseTemplateVo.getDirectionId());
        course.setDirectionName(null);
        course.setInvocationSubMajorIds(null);
        course.setSourceId(c.getId());
        course.setMajorId(c.getMajorId() == null ? trainingSchemeVo.getMajorId() : c.getMajorId());
        course.setCategoryId(trainingSchemeVo.getCategoryId() == null ? c.getCategoryId():trainingSchemeVo.getCategoryId());
        if (DictContent.DISCIPLINE_CORE_COURSES_SCHEDULE.equals(c.getCourseModule())
                || (DictContent.MAJOR_COURSES_SCHEDULE.equals(c.getCourseModule()) && "3".equals(c.getCourseAttr()))) {
            // Applicability belongs to the source course, not the invoking scheme's discipline.
            course.setCategoryId(c.getCategoryId());
        }
        course.setVersion(trainingSchemeVo.getVersion());
        course.setTemplateType(2);
        course.setBindStatus(2);
        course.setId(null);
        if(ObjectUtils.isNotEmpty(courseTemplateVo.getCourseModule())){
            course.setCourseModule(courseTemplateVo.getCourseModule());
            course.setCourseModuleChildren(courseTemplateVo.getCourseModuleChildren());
        }
        if(ObjectUtils.isNotEmpty(courseTemplateVo.getCourseModuleChildren())){
            course.setCourseModuleChildren(courseTemplateVo.getCourseModuleChildren());
        }
        if(ObjectUtils.isNotEmpty(courseTemplateVo.getMajorId())){
            course.setMajorId(courseTemplateVo.getMajorId());
        }
        if (CourseInvocationScope.isDirectionScoped(course) || courseTemplateVo.getSubMajorId() != null) {
            course.setSubMajorId(courseTemplateVo.getSubMajorId());
        }
        if(ObjectUtils.isNotEmpty(courseTemplateVo.getLocation())){
            course.setLocation(courseTemplateVo.getLocation());
        }
        if(ObjectUtils.isNotEmpty(courseTemplateVo.getProgramLevel())){
            course.setProgramLevel(courseTemplateVo.getProgramLevel());
        }
        if ("2".equals(course.getType())) {
            course.setDirectionId(null);
            course.setMajorId(null);
            course.setSubMajorId(null);
            course.setInvocationSubMajorIds(null);
        }
        if (course.getMajorId() != null && (course.getType() == null
                || "1".equals(course.getType()) || "3".equals(course.getType()))) {
            // Invocation scope belongs to the selected tree node, not the source course's applicability.
            course.setCategoryId(trainingSchemeVo.getCategoryId() == null ? c.getCategoryId() : trainingSchemeVo.getCategoryId());
            course.setSubMajorId(courseTemplateVo.getSubMajorId());
            course.setMajorIds(Collections.singletonList(course.getMajorId()));
            List<StandardMajor> directions = standardMajorMapper.selectStandardMajorByParentId(course.getMajorId());
            course.setSubMajorIds(course.getSubMajorId() == null
                    ? directions.stream().map(StandardMajor::getId).collect(Collectors.toList())
                    : Collections.singletonList(course.getSubMajorId()));
            StandardMajor major = standardMajorMapper.selectStandardMajorById(course.getMajorId());
            if (major != null && major.getCategoryId() != null) course.setCategoryId(major.getCategoryId());
            course.setMajorName(major == null ? null : major.getName());
            course.setSubMajorNames(directions.stream().filter(item -> course.getSubMajorIds().contains(item.getId()))
                    .map(StandardMajor::getName).filter(Objects::nonNull).collect(Collectors.toList()));
            course.setSubMajorName(String.join("、", course.getSubMajorNames()));
        }
        UserUtils.clearAndRefreshObj(course);
        return course;
    }

    private CourseTemplateVo invocationTarget(CourseTemplateVo request, TrainingSchemeVo scheme, Course source) {
        CourseTemplateVo target = new CourseTemplateVo();
        BeanUtils.copyProperties(request, target);
        if (target.getMajorId() == null) {
            target.setMajorId(scheme.getMajorId() != null ? scheme.getMajorId() : source.getMajorId());
        }
        if (StringUtils.isBlank(target.getCourseModule())) {
            target.setCourseModule(source.getCourseModule());
            target.setCourseModuleChildren(source.getCourseModuleChildren());
        }
        if (target.getLocation() == null) target.setLocation(source.getLocation());
        if (target.getProgramLevel() == null) target.setProgramLevel(source.getProgramLevel());
        if ("2".equals(source.getType())) target.setDirectionId(null);
        return target;
    }

    /**
     * 刷新历史学年安排为 6(贯穿4年)/7(多学期排课) 的课程，转成 t_csys_course_ref_schedule 多行(1-5)格式。
     * 取数：t_csys_training_scheme_course_schedule 已展开的排课明细。
     *   - 调用的课程(source_id 非空)：取自身 course_id 的排课明细
     *   - 源课程(source_id 为空)：取其被调用课程(source_id = 该源课程)的排课明细
     * 幂等：若课程已存在 1-5 的有效关联行且无 6/7 行，则跳过。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> refreshLegacySchedule() {
        Map<String, Object> summary = new LinkedHashMap<>();
        int refreshed = 0, skippedAlready = 0, noData = 0, rowsInserted = 0;

        // 1. 检测历史 6/7 课程(课程表字段或关联表行命中其一)
        List<Long> courseIds = courseMapper.selectLegacyScheduleCourseIds();
        if (ObjectUtils.isEmpty(courseIds)) {
            summary.put("detected", 0);
            summary.put("refreshed", 0);
            summary.put("skippedAlready", 0);
            summary.put("noData", 0);
            summary.put("rowsInserted", 0);
            return summary;
        }
        // 复用 selectCoursesByIds：已 left join t_csys_course_ref_schedule 填充 courseScheduleList，并带 sourceId/hours/timeWeek/unit
        List<Course> courses = courseMapper.selectCoursesByIds(courseIds);

        for (Course course : courses) {
            List<CourseSchedule> existing = course.getCourseScheduleList();
            // Keep the explicit four-year choice; expanding it would lose the final-term rule.
            if (ObjectUtils.isNotEmpty(existing) && existing.stream()
                    .anyMatch(row -> "6".equals(row.getSemesterSchedule()))) {
                skippedAlready++;
                continue;
            }
            boolean hasValid = false, hasLegacy = false;
            if (ObjectUtils.isNotEmpty(existing)) {
                for (CourseSchedule cs : existing) {
                    String s = cs.getSemesterSchedule();
                    if ("6".equals(s) || "7".equals(s)) {
                        hasLegacy = true;
                    } else if (ObjectUtils.isNotEmpty(s)) {
                        hasValid = true;
                    }
                }
            }
            // 已是 1-5 多行且无 6/7 -> 已刷新过，跳过(幂等)
            if (hasValid && !hasLegacy) {
                skippedAlready++;
                continue;
            }
            // 清掉残留的 6/7 行
            if (hasLegacy) {
                courseScheduleMapper.deleteLegacyByCourseId(course.getId());
            }

            // 2. 取排课明细：调用课程用自身，源课程用其被调用课程
            List<Long> lookupCourseIds = new ArrayList<>();
            if (course.getSourceId() != null) {
                // 调用课程
                lookupCourseIds.add(course.getId());
            } else {
                // 源课程：取被调用课程
                List<Course> copies = courseMapper.selectCourseBySourceId(course.getId());
                if (ObjectUtils.isNotEmpty(copies)) {
                    for (Course copy : copies) {
                        lookupCourseIds.add(copy.getId());
                    }
                }
            }
            List<TrainingSchemeCourseSchedule> detailRows =
                    ObjectUtils.isNotEmpty(lookupCourseIds)
                            ? trainingSchemeCourseScheduleMapper.selectByCourseIds(lookupCourseIds)
                            : Collections.emptyList();
            if (ObjectUtils.isEmpty(detailRows)) {
                noData++;
                continue;
            }

            // 3. 按 semesterSchedule 分组：term->semesterSchedule = (term+1)/2；学期归属按组内 term 奇偶推断
            Map<Integer, List<TrainingSchemeCourseSchedule>> grouped = new LinkedHashMap<>();
            for (TrainingSchemeCourseSchedule r : detailRows) {
                if (r.getTerm() == null) {
                    continue;
                }
                int semester = (r.getTerm() + 1) / 2;
                grouped.computeIfAbsent(semester, k -> new ArrayList<>()).add(r);
            }
            if (grouped.isEmpty()) {
                noData++;
                continue;
            }

            // 4. 每组生成一条 t_csys_course_ref_schedule 行
            for (Map.Entry<Integer, List<TrainingSchemeCourseSchedule>> entry : grouped.entrySet()) {
                int semester = entry.getKey();
                List<TrainingSchemeCourseSchedule> group = entry.getValue();
                boolean hasOdd = false, hasEven = false;
                Double teachHours = null, practiceHours = null;
                for (TrainingSchemeCourseSchedule r : group) {
                    int t = r.getTerm();
                    if (t % 2 == 0) {
                        hasEven = true;
                    } else {
                        hasOdd = true;
                    }
                    if (teachHours == null) {
                        teachHours = r.getTeachHours();
                    }
                    if (practiceHours == null) {
                        practiceHours = r.getPracticeHours();
                    }
                }
                String springAutumn = (hasOdd && hasEven) ? "5" : (hasEven ? "2" : "1");
                CourseSchedule ns = new CourseSchedule();
                ns.setCourseId(course.getId());
                ns.setSemesterSchedule(String.valueOf(semester));
                ns.setSpringAutumn(springAutumn);
                ns.setTeachHours(teachHours);
                ns.setPracticeHours(practiceHours);
                ns.setTimeWeek(course.getTimeWeek());
                ns.setUnit(course.getUnit());
                courseScheduleMapper.insert(ns);
                rowsInserted++;
            }
            refreshed++;
        }

        summary.put("detected", courses.size());
        summary.put("refreshed", refreshed);
        summary.put("skippedAlready", skippedAlready);
        summary.put("noData", noData);
        summary.put("rowsInserted", rowsInserted);
        return summary;
    }

    /**
     * 将总库课程的毕业要求绑定同步到培养方案中对应的课程，仅追加不覆盖。
     * 映射：总库毕业要求 id -> 方案毕业要求 id，通过方案毕业要求的 source_id 匹配。
     * 方案未生成毕业要求树(无任何方案毕业要求)时，message 明确提示。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> syncGraduationFromSource(Long trainingSchemeId) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("skippedExempt", 0);
        int coursesSynced = 0, rowsInserted = 0, skippedExisting = 0, skippedUnmapped = 0, skippedNoSourceBinding = 0;
        int totalInvoked = 0, withSourceBinding = 0;

        // 1. 培养方案下的被调用课程(source_id 非空)
        List<TrainingSchemeRefCourse> refCourses =
                trainingSchemeRefCourseMapper.selectTrainingSchemeRefCourseByTrainingSchemeVoId(trainingSchemeId);
        if (ObjectUtils.isEmpty(refCourses)) {
            summary.put("message", "培养方案下没有可同步的课程");
            putSyncSummary(summary, 0, 0, 0, 0, 0);
            return summary;
        }
        List<Long> invokedCourseIds = refCourses.stream()
                .map(TrainingSchemeRefCourse::getCourseId).collect(Collectors.toList());
        // selectCoursesByIds 已带 source_id
        List<Course> invokedCourses = courseMapper.selectCoursesByIds(invokedCourseIds);

        // 只处理有源课程的被调用课程
        Map<Long, Long> invokedToSource = new LinkedHashMap<>();
        List<Long> sourceIds = invokedCourses.stream().map(Course::getSourceId)
                .filter(Objects::nonNull).distinct().collect(Collectors.toList());
        Set<Long> unifiedIds = sourceIds.isEmpty() ? Collections.emptySet() : courseMapper.selectCoursesByIds(sourceIds)
                .stream().filter(c -> Integer.valueOf(1).equals(c.getUnifiedCourse())).map(Course::getId).collect(Collectors.toSet());
        int skippedExempt = 0;
        for (Course c : invokedCourses) {
            if (c.getSourceId() != null) {
                if (!"2".equals(c.getType()) && !"4".equals(c.getType()) && !unifiedIds.contains(c.getSourceId())) {
                    skippedExempt++;
                    continue;
                }
                invokedToSource.put(c.getId(), c.getSourceId());
            }
        }
        summary.put("skippedExempt", skippedExempt);
        totalInvoked = invokedToSource.size();
        if (invokedToSource.isEmpty()) {
            summary.put("message", skippedExempt > 0 ? "非统设课程在培养方案中绑定，已跳过；已有绑定保持不变。"
                    : "培养方案下没有可同步的课程(无被调用课程)");
            putSyncSummary(summary, 0, 0, 0, 0, 0);
            return summary;
        }

        // 2. 总库毕业要求 source_id -> 方案毕业要求 id 的映射
        List<StandardGraduation> schemeGraduations =
                standardGraduationMapper.selectSchemeGraduationWithSourceBySchemeId(trainingSchemeId);
        Map<Long, Long> sourceToSchemeGradId = new HashMap<>();
        boolean schemeHasGraduationTree = ObjectUtils.isNotEmpty(schemeGraduations);
        if (schemeHasGraduationTree) {
            for (StandardGraduation sg : schemeGraduations) {
                if (sg.getSourceId() != null) {
                    sourceToSchemeGradId.putIfAbsent(sg.getSourceId(), sg.getId());
                }
            }
        }

        // 3. 源课程的毕业要求绑定(总库)：sourceCourseId -> graduationId集合
        List<Long> sourceCourseIds = new ArrayList<>(new HashSet<>(invokedToSource.values()));
        List<CourseRefGraduation> sourceBindings =
                courseRefGraduationMapper.selectCourseTargetRefGraduationByCourseIds(sourceCourseIds);
        Map<Long, List<Long>> sourceToGradIds = new HashMap<>();
        if (ObjectUtils.isNotEmpty(sourceBindings)) {
            for (CourseRefGraduation ref : sourceBindings) {
                sourceToGradIds.computeIfAbsent(ref.getCourseId(), k -> new ArrayList<>())
                        .add(ref.getGraduationId());
            }
        }
        for (Long sourceCourseId : invokedToSource.values()) {
            if (ObjectUtils.isNotEmpty(sourceToGradIds.get(sourceCourseId))) {
                withSourceBinding++;
            }
        }

        // 4. 被调用课程已有绑定，构造 (courseId+graduationId) 集合用于跳过
        List<CourseRefGraduation> existing =
                courseRefGraduationMapper.selectExistingRefByCourseIds(new ArrayList<>(invokedToSource.keySet()));
        Set<String> existingKeys = new HashSet<>();
        if (ObjectUtils.isNotEmpty(existing)) {
            for (CourseRefGraduation ref : existing) {
                existingKeys.add(ref.getCourseId() + "_" + ref.getGraduationId());
            }
        }

        // 5. 逐课程追加未存在的绑定
        List<CourseRefGraduation> toInsert = new ArrayList<>();
        for (Map.Entry<Long, Long> entry : invokedToSource.entrySet()) {
            Long invokedCourseId = entry.getKey();
            Long sourceCourseId = entry.getValue();
            List<Long> sourceGradIds = sourceToGradIds.get(sourceCourseId);
            if (ObjectUtils.isEmpty(sourceGradIds)) {
                skippedNoSourceBinding++;
                continue;
            }
            boolean anyInserted = false;
            for (Long sourceGradId : sourceGradIds) {
                if (sourceGradId == null) continue;
                // 未映射的要求仅引用在课程上，不写入方案毕业要求树。
                Long schemeGradId = sourceToSchemeGradId.getOrDefault(sourceGradId, sourceGradId);
                String key = invokedCourseId + "_" + schemeGradId;
                if (existingKeys.contains(key) || existingKeys.contains(invokedCourseId + "_" + sourceGradId)) {
                    skippedExisting++;
                    continue;
                }
                existingKeys.add(key);
                CourseRefGraduation ref = new CourseRefGraduation();
                ref.setCourseId(invokedCourseId);
                ref.setGraduationId(schemeGradId);
                toInsert.add(ref);
                rowsInserted++;
                anyInserted = true;
            }
            if (anyInserted) {
                coursesSynced++;
            }
        }

        if (!toInsert.isEmpty()) {
            courseRefGraduationMapper.insertCourseTargetRefGraduationList(toInsert);
            // 刷新课程绑定状态
            for (CourseRefGraduation ref : toInsert) {
                courseMapper.updateBindStatusById(ref.getCourseId(), CourseConstant.COURSE_BIND_STATUS_TRUE);
            }
        }

        // 6. 生成提示信息
        summary.put("message", buildSyncMessage(totalInvoked, withSourceBinding,
                rowsInserted, skippedExisting, skippedNoSourceBinding)
                + (skippedExempt > 0 ? " 非统设课程跳过" + skippedExempt + "门；已有绑定保持不变。" : ""));
        putSyncSummary(summary, coursesSynced, rowsInserted, skippedExisting, skippedUnmapped, skippedNoSourceBinding);
        return summary;
    }

    /**
     * 根据同步结果构造提示信息：
     * - 有源课程但无总库绑定：提示源课程未绑定毕业要求
     * - 其余：给出同步结果概览
     */
    private String buildSyncMessage(int totalInvoked, int withSourceBinding,
                                    int rowsInserted, int skippedExisting, int skippedNoSourceBinding) {
        if (withSourceBinding == 0) {
            return "被调用的课程在总库均未绑定毕业要求，无可同步内容。";
        }
        return String.format(
                "同步完成：共 %d 门被调用课程，新增绑定 %d 条；已存在跳过 %d 条，"
                        + "源课程未绑定毕业要求跳过 %d 门。",
                totalInvoked, rowsInserted, skippedExisting, skippedNoSourceBinding);
    }

    private void putSyncSummary(Map<String, Object> summary, int coursesSynced, int rowsInserted,
                                int skippedExisting, int skippedUnmapped, int skippedNoSourceBinding) {
        summary.put("coursesSynced", coursesSynced);
        summary.put("rowsInserted", rowsInserted);
        summary.put("skippedExisting", skippedExisting);
        summary.put("skippedUnmapped", skippedUnmapped);
        summary.put("skippedNoSourceBinding", skippedNoSourceBinding);
    }
}
