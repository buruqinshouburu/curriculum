package com.doinner.csys.dao;

import com.doinner.csys.domain.TrainingSchemeCourseSchedule;
import com.doinner.csys.domain.statisticsVo.StandardCultivationTargetStatisticsVo;
import com.doinner.csys.domain.statisticsVo.TrainingSchemeCourseScheduleStatisticsVo;
import com.doinner.csys.domain.vo.CourseChooseStatusVo;
import com.doinner.csys.domain.vo.CourseQuoteMajorVo;
import com.doinner.csys.domain.vo.TeachingPlanSchemeVo;
import com.doinner.csys.domain.vo.TrainingSchemeCourseScheduleVo;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 培养方案排课Mapper接口
 *
 * @author doinner
 */
public interface TrainingSchemeCourseScheduleMapper {
    /**
     * 查询培养方案排课
     *
     * @param id 培养方案排课主键
     * @return 培养方案排课
     */
    TrainingSchemeCourseSchedule selectTrainingSchemeCourseScheduleById(Long id);

    /**
     * 查询培养方案排课列表
     *
     * @param trainingSchemeCourseSchedule 培养方案排课
     * @return 培养方案排课集合
     */
    List<TrainingSchemeCourseScheduleVo> selectTrainingSchemeCourseScheduleList(TrainingSchemeCourseSchedule trainingSchemeCourseSchedule);

    /**
     * 新增培养方案排课
     *
     * @param trainingSchemeCourseSchedule 培养方案排课
     * @return 结果
     */
    int insertTrainingSchemeCourseSchedule(TrainingSchemeCourseSchedule trainingSchemeCourseSchedule);

    /**
     * 批量新增培养方案排课
     *
     * @param trainingSchemeCourseSchedules 培养方案排课
     * @return 结果
     */
    int insertTrainingSchemeCourseSchedules(@Param("trainingSchemeCourseSchedules") List<TrainingSchemeCourseSchedule> trainingSchemeCourseSchedules);

    /**
     * 修改培养方案排课
     *
     * @param trainingSchemeCourseSchedule 培养方案排课
     * @return 结果
     */
    int updateTrainingSchemeCourseSchedule(TrainingSchemeCourseSchedule trainingSchemeCourseSchedule);

    /**
     * 更新排课在当前学期内的排序号
     *
     * @param trainingSchemeCourseSchedule 含 id 与 sortOrder 的排课记录
     * @return 结果
     */
    int updateScheduleSortOrder(TrainingSchemeCourseSchedule trainingSchemeCourseSchedule);

    /**
     * 删除培养方案排课
     *
     * @param id 培养方案排课主键
     * @return 结果
     */
    int deleteTrainingSchemeCourseScheduleById(Long id);

    /**
     * 批量删除培养方案排课
     *
     * @param ids 需要删除的数据主键集合
     * @return 结果
     */
    int deleteTrainingSchemeCourseScheduleByIds(Long[] ids);

    void deleteTrainingSchemeCourseScheduleByTrainingSchemeId(Long trainingSchemeId);

    void deleteTrainingSchemeCourseScheduleByTrainingSchemeIds(Long[] schemeIds);

    List<TrainingSchemeCourseScheduleStatisticsVo> selectHoursBySchemeId(@Param("schemeId") Long schemeId);

    List<TrainingSchemeCourseScheduleStatisticsVo> selectHoursBySchemeIds(@Param("schemeIds") List<Long> schemeIds);

    List<StandardCultivationTargetStatisticsVo> selectCourseTypeBySchemeId(@Param("schemeId") Long schemeId);

    List<StandardCultivationTargetStatisticsVo> selectCourseTypeBySchemeIds(@Param("schemeIds") List<Long> schemeIds);

    int deleteByCourseIds(@Param("ids") List<Long> ids);

    /**
     * 按培养方案逻辑删除排课记录（sysflag = 2）。
     */
    int softDeleteBySchemeId(@Param("schemeId") Long schemeId);

    /**
     * 按调用课程id集合逻辑删除排课记录（sysflag = 2）。
     */
    int softDeleteByCourseIds(@Param("ids") List<Long> ids);

    /**
     * 查询某培养方案排课表中关联的全部课程 id（用于删除培养方案时补齐孤立排课课程）。
     */
    List<Long> selectCourseIdsBySchemeId(@Param("schemeId") Long schemeId);

    /**
     * 按课程id集合查询排课明细(course_id / term / teach_hours / practice_hours)，
     * 供历史 6/7 课程刷新为 t_csys_course_ref_schedule 新格式时取数。
     *
     * @param courseIds 课程id集合
     * @return 排课明细集合
     */
    List<TrainingSchemeCourseSchedule> selectByCourseIds(@Param("courseIds") List<Long> courseIds);

    /**
     * 查询课程被选用情况（用于"课程被选用情况表"导出）。
     * 入参为源课程ID集合，通过 source_id 定位被选用课程(被各培养方案引用排课的课程实例)，
     * 选用单位/专业类/专业取自被选用课程自身字段。
     *
     * @param sourceCourseIds 源课程id集合
     * @return 课程被选用情况VO集合
     */
    List<CourseChooseStatusVo> selectCourseChooseStatus(@Param("sourceCourseIds") List<Long> sourceCourseIds);

    /**
     * 按源课程id查询引用该课程的专业类(去重)。
     * <p>取数逻辑与 {@link #selectCourseChooseStatus} 同源：通过 source_id 定位被选用课程(c2)，
     * 再经排课表(tcs)关联培养方案(ts)，从培养方案维度取 major_id(专业类) / category_id(门类)。
     * 门类名取自 t_csys_training_scheme_category，专业类名取自 t_csys_std_major，按 major_id 去重。
     *
     * @param sourceCourseId 源课程id
     * @return 引用该课程的专业类集合(去重)
     */
    List<CourseQuoteMajorVo> selectQuoteMajorsBySourceCourseId(@Param("sourceCourseId") Long sourceCourseId);

    /**
     * 教学计划编辑页 tab：源课被哪些培养方案引用（按 scheme 去重）。
     * 同一方案下源课被引用多次时 quoteCourseCount &gt; 1。
     */
    List<TeachingPlanSchemeVo> selectQuoteSchemesBySourceCourseId(@Param("sourceCourseId") Long sourceCourseId);

    /**
     * 源课在指定培养方案下的全部调用课 id（同一方案可能引用多次，返回多条 c2.id）。
     */
    List<Long> selectQuoteCourseIdsBySourceAndScheme(@Param("sourceCourseId") Long sourceCourseId,
                                                    @Param("schemeId") Long schemeId);
}
