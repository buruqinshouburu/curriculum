package com.doinner.csys;

import com.doinner.common.core.domain.Message;
import com.doinner.csys.dao.*;
import com.doinner.csys.domain.Course;
import com.doinner.csys.domain.TrainingSchemeRefCourse;
import com.doinner.csys.domain.vo.CourseChooseStatusVo;
import com.doinner.csys.domain.vo.TrainingSchemeVo;
import com.doinner.csys.entity.csys.CourseChooseStatusGenerator;
import com.doinner.csys.entity.csys.model.CourseChooseStatusModel;
import com.doinner.csys.io.service.impl.ExportServiceImpl;
import com.doinner.csys.service.CurriculumService;
import com.doinner.csys.service.impl.TrainingServiceImpl;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class SchemeDeleteAndChooseStatusTest {

    @Test
    void chooseStatusExcludesDeletedSchemesAndFormatsPracticalDurations() throws Exception {
        UnpooledDataSource dataSource = new UnpooledDataSource(
                "org.h2.Driver",
                "jdbc:h2:mem:choose_status_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                ""
        );
        try (Connection conn = dataSource.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("DROP ALL OBJECTS");
            stmt.execute("CREATE TABLE t_csys_course (id BIGINT PRIMARY KEY, name VARCHAR(200), code VARCHAR(100), type VARCHAR(10), source_id BIGINT, hours DOUBLE, time_Week DOUBLE, unit VARCHAR(10), sysflag INT DEFAULT 0)");
            stmt.execute("CREATE TABLE t_csys_training_scheme (id BIGINT PRIMARY KEY, name VARCHAR(200), college_id BIGINT, major_id BIGINT, sysflag INT DEFAULT 0)");
            stmt.execute("CREATE TABLE t_csys_training_scheme_ref_course (id BIGINT PRIMARY KEY, scheme_id BIGINT, course_id BIGINT)");
            stmt.execute("CREATE TABLE t_csys_training_scheme_course_schedule (id BIGINT PRIMARY KEY, scheme_id BIGINT, course_id BIGINT, term INT, hours DOUBLE, teach_hours DOUBLE, practice_hours DOUBLE, sysflag INT DEFAULT 0)");
            stmt.execute("CREATE TABLE sys_dept (dept_id BIGINT PRIMARY KEY, dept_name VARCHAR(200), del_flag INT DEFAULT 0)");
            stmt.execute("CREATE TABLE t_csys_std_major (id BIGINT PRIMARY KEY, name VARCHAR(200))");
            stmt.execute("CREATE TABLE t_csys_scheme_ref_major (scheme_id BIGINT, major_id BIGINT)");

            stmt.execute("INSERT INTO sys_dept VALUES (10, '理学院', 0)");
            stmt.execute("INSERT INTO t_csys_std_major VALUES (100, '数学类'), (101, '信息与计算科学'), (102, '应用数学')");

            // 有效培养方案 1 与已删除培养方案 2
            stmt.execute("INSERT INTO t_csys_training_scheme VALUES (1, '2026数学方案', 10, 100, 0)");
            stmt.execute("INSERT INTO t_csys_training_scheme VALUES (2, '已删除旧方案', 10, 100, 2)");
            stmt.execute("INSERT INTO t_csys_scheme_ref_major VALUES (1, 101), (2, 102)");

            // 源课程：1001 普通课程，1002 实践训练课目(周)，1003 实践项目(学时)
            stmt.execute("INSERT INTO t_csys_course VALUES (1001, '高等数学', 'C001', '1', NULL, 48, NULL, NULL, 0)");
            stmt.execute("INSERT INTO t_csys_course VALUES (1002, '军事基础训练', 'T001', '2', NULL, NULL, 2, '1', 0)");
            stmt.execute("INSERT INTO t_csys_course VALUES (1003, '毕业综合实践', 'P001', '4', NULL, NULL, 16, '2', 0)");

            // 复制到有效方案 1 的课程
            stmt.execute("INSERT INTO t_csys_course VALUES (2001, '高等数学', 'C001', '1', 1001, 48, NULL, NULL, 0)");
            stmt.execute("INSERT INTO t_csys_course VALUES (2002, '军事基础训练', 'T001', '2', 1002, NULL, 2, '1', 0)");
            stmt.execute("INSERT INTO t_csys_course VALUES (2003, '毕业综合实践', 'P001', '4', 1003, NULL, 16, '2', 0)");
            stmt.execute("INSERT INTO t_csys_training_scheme_ref_course VALUES (1, 1, 2001), (2, 1, 2002), (3, 1, 2003)");
            stmt.execute("INSERT INTO t_csys_training_scheme_course_schedule VALUES (1, 1, 2001, 1, 48, 32, 16, 0)");
            stmt.execute("INSERT INTO t_csys_training_scheme_course_schedule VALUES (2, 1, 2002, 2, NULL, NULL, NULL, 0)");
            stmt.execute("INSERT INTO t_csys_training_scheme_course_schedule VALUES (3, 1, 2003, 7, NULL, NULL, NULL, 0)");

            // 残留于已删除方案 2 的孤立复制课程与排课（验证查询层已屏蔽）
            stmt.execute("INSERT INTO t_csys_course VALUES (3001, '高等数学', 'C001', '1', 1001, 64, NULL, NULL, 0)");
            stmt.execute("INSERT INTO t_csys_course VALUES (3002, '军事基础训练', 'T001', '2', 1002, NULL, 3, '1', 0)");
            stmt.execute("INSERT INTO t_csys_training_scheme_ref_course VALUES (4, 2, 3001), (5, 2, 3002)");
            stmt.execute("INSERT INTO t_csys_training_scheme_course_schedule VALUES (4, 2, 3001, 1, 64, 48, 16, 0)");
            stmt.execute("INSERT INTO t_csys_training_scheme_course_schedule VALUES (5, 2, 3002, 2, NULL, NULL, NULL, 0)");
        }

        Configuration config = new Configuration(new Environment("test", new JdbcTransactionFactory(), dataSource));
        config.setMapUnderscoreToCamelCase(true);
        for (String name : Arrays.asList("CourseMapper.xml", "TrainingSchemeCourseScheduleMapper.xml")) {
            File mapperXml = new File("csys-service/src/main/resources/mapper/csys/" + name);
            if (!mapperXml.exists()) {
                mapperXml = new File("src/main/resources/mapper/csys/" + name);
            }
            try (InputStream in = new FileInputStream(mapperXml)) {
                new XMLMapperBuilder(in, config, mapperXml.getAbsolutePath(), config.getSqlFragments()).parse();
            }
        }
        SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(config);

        try (SqlSession session = factory.openSession()) {
            TrainingSchemeCourseScheduleMapper mapper = session.getMapper(TrainingSchemeCourseScheduleMapper.class);
            CourseMapper courseSqlMapper = session.getMapper(CourseMapper.class);
            List<Long> sourceIds = Arrays.asList(1001L, 1002L, 1003L);
            List<CourseChooseStatusVo> vos = mapper.selectCourseChooseStatus(sourceIds);

            // 仅命中有效方案 1 的 3 条记录，完全排除已删除方案 2
            assertEquals(3, vos.size());
            assertTrue(vos.stream().allMatch(v -> "信息与计算科学".equals(v.getMajorName())));

            // selectCourseBySourceId 同样在查询层排除已删除培养方案（即使历史数据 c.sysflag 仍为 0）
            List<Course> activeInvoked1001 = courseSqlMapper.selectCourseBySourceId(1001L);
            assertEquals(1, activeInvoked1001.size());
            assertEquals(2001L, activeInvoked1001.get(0).getId());

            CurriculumService curriculumService = mock(CurriculumService.class);
            when(curriculumService.selectCourseById(sourceIds)).thenReturn(Arrays.asList(
                    course(1001L, "高等数学", "C001", "1"),
                    course(1002L, "军事基础训练", "T001", "2"),
                    course(1003L, "毕业综合实践", "P001", "4")
            ));

            ExportServiceImpl exportService = new ExportServiceImpl();
            ReflectionTestUtils.setField(exportService, "curriculumService", curriculumService);
            ReflectionTestUtils.setField(exportService, "trainingSchemeCourseScheduleMapper", mapper);

            List<CourseChooseStatusModel> models = exportService.buildCourseChooseStatusModels(sourceIds);
            assertEquals(3, models.size());

            // 普通课程：第1学期 32+16=48，termTexts 保持为空
            CourseChooseStatusModel.CourseSelectionRow courseRow = models.get(0).getRows().get(0);
            assertEquals(48.0, courseRow.getTermHours()[0]);
            assertNull(courseRow.getTermTexts()[0]);

            // 实践训练课目：第2学期 2周
            CourseChooseStatusModel.CourseSelectionRow trainingRow = models.get(1).getRows().get(0);
            assertEquals(2.0, trainingRow.getTermHours()[1]);
            assertEquals("2周", trainingRow.getTermTexts()[1]);

            // 实践项目：第7学期 16学时
            CourseChooseStatusModel.CourseSelectionRow practicalRow = models.get(2).getRows().get(0);
            assertEquals(16.0, practicalRow.getTermHours()[6]);
            assertEquals("16学时", practicalRow.getTermTexts()[6]);

            // Excel 导出同样兼容带单位时长与普通学时
            CourseChooseStatusGenerator generator = new CourseChooseStatusGenerator();
            try (XSSFWorkbook wb = generator.generate(models)) {
                XSSFSheet sheet = wb.getSheetAt(0);
                assertEquals("48", sheet.getRow(4).getCell(5).getStringCellValue());
                assertEquals("2周", sheet.getRow(5).getCell(6).getStringCellValue());
                assertEquals("16学时", sheet.getRow(6).getCell(11).getStringCellValue());
            }
        }
    }

    @Test
    void deleteTrainingSchemeSoftDeletesCopiedDataAndKeepsRelationTablesRecoverable() {
        TrainingServiceImpl service = new TrainingServiceImpl();
        TrainingSchemeMapper schemeMapper = mock(TrainingSchemeMapper.class);
        TrainingSchemeRefCourseMapper refCourseMapper = mock(TrainingSchemeRefCourseMapper.class);
        TrainingSchemeCourseScheduleMapper scheduleMapper = mock(TrainingSchemeCourseScheduleMapper.class);
        CourseMapper courseMapper = mock(CourseMapper.class);
        CourseRefKnowledgeUnitMapper courseRefKuMapper = mock(CourseRefKnowledgeUnitMapper.class);
        SchemeCourseRefGraduationMapper schemeCourseRefGradMapper = mock(SchemeCourseRefGraduationMapper.class);
        SchemeDetailMapper schemeDetailMapper = mock(SchemeDetailMapper.class);
        StandardGraduationMapper gradMapper = mock(StandardGraduationMapper.class);
        StandardCultivationTargetMapper targetMapper = mock(StandardCultivationTargetMapper.class);
        SchemeRefMajorMapper schemeRefMajorMapper = mock(SchemeRefMajorMapper.class);

        ReflectionTestUtils.setField(service, "trainingSchemeMapper", schemeMapper);
        ReflectionTestUtils.setField(service, "trainingSchemeRefCourseMapper", refCourseMapper);
        ReflectionTestUtils.setField(service, "trainingSchemeCourseScheduleMapper", scheduleMapper);
        ReflectionTestUtils.setField(service, "courseMapper", courseMapper);
        ReflectionTestUtils.setField(service, "courseRefKnowledgeUnitMapper", courseRefKuMapper);
        ReflectionTestUtils.setField(service, "schemeCourseRefGraduationMapper", schemeCourseRefGradMapper);
        ReflectionTestUtils.setField(service, "schemeDetailMapper", schemeDetailMapper);
        ReflectionTestUtils.setField(service, "standardGraduationMapper", gradMapper);
        ReflectionTestUtils.setField(service, "standardCultivationTargetMapper", targetMapper);
        ReflectionTestUtils.setField(service, "schemeRefMajorMapper", schemeRefMajorMapper);

        TrainingSchemeVo schemeVo = new TrainingSchemeVo();
        schemeVo.setId(88L);
        schemeVo.setName("待删培养方案");
        schemeVo.setStatus(0);
        when(schemeMapper.selectTrainingSchemeById(88L)).thenReturn(schemeVo);
        when(schemeMapper.deleteTrainingScheme(88L)).thenReturn(1);

        // ref_course 包含 201(复制课) 与 100(误绑的源课)，schedule 包含 202(孤立排课复制课)
        TrainingSchemeRefCourse ref1 = new TrainingSchemeRefCourse();
        ref1.setSchemeId(88L);
        ref1.setCourseId(201L);
        TrainingSchemeRefCourse refSource = new TrainingSchemeRefCourse();
        refSource.setSchemeId(88L);
        refSource.setCourseId(100L);
        when(refCourseMapper.selectTrainingSchemeRefCourseByTrainingSchemeVoId(88L)).thenReturn(Arrays.asList(ref1, refSource));
        when(scheduleMapper.selectCourseIdsBySchemeId(88L)).thenReturn(Collections.singletonList(202L));
        // selectCopiedCourseIdsByIds 严格只返回复制课程 201、202，保护源库课程 100
        when(courseMapper.selectCopiedCourseIdsByIds(Arrays.asList(201L, 100L, 202L))).thenReturn(Arrays.asList(201L, 202L));

        int deleted = service.deleteTrainingSchemeById(88L);
        assertEquals(1, deleted);

        List<Long> expectedCopied = Arrays.asList(201L, 202L);
        // 验证仅做逻辑删除（sysflag = 2）
        verify(scheduleMapper).softDeleteByCourseIds(expectedCopied);
        verify(schemeCourseRefGradMapper).deleteByQuoteCourseIds(expectedCopied);
        verify(courseMapper).deleteCourseByIds(expectedCopied);
        verify(scheduleMapper).softDeleteBySchemeId(88L);
        verify(schemeCourseRefGradMapper).deleteBySchemeId(88L);
        verify(targetMapper).softDeleteStandardCultivationTargetBySchemeId(88L);
        verify(gradMapper).softDeleteStandardGraduationBySchemeId(88L);
        verify(schemeMapper).deleteTrainingScheme(88L);

        // 验证不物理删除任何表及中间关联表（保留可恢复性）
        verify(courseMapper, never()).removeCourseByIds(anyList());
        verify(courseRefKuMapper, never()).deleteByCourseIds(anyList());
        verify(refCourseMapper, never()).deleteTrainingSchemeRefCourseByCourseIds(anyList());
        verify(refCourseMapper, never()).deleteTrainingSchemeRefCourseBySchemeId(anyLong());
        verify(scheduleMapper, never()).deleteByCourseIds(anyList());
        verify(scheduleMapper, never()).deleteTrainingSchemeCourseScheduleByTrainingSchemeId(anyLong());
        verify(schemeDetailMapper, never()).deleteSchemeDetailBySchemeId(anyLong());
        verify(targetMapper, never()).deleteStandardCultivationTargetBySchemeId(anyLong());
        verify(gradMapper, never()).deleteStandardGraduationBySchemeId(anyLong());
        verify(schemeRefMajorMapper, never()).deleteBySchemeId(anyLong());
    }

    @Test
    void batchDeleteValidatesAllSchemesBeforeDeletingAny() {
        TrainingServiceImpl service = new TrainingServiceImpl();
        TrainingSchemeMapper schemeMapper = mock(TrainingSchemeMapper.class);
        ReflectionTestUtils.setField(service, "trainingSchemeMapper", schemeMapper);

        TrainingSchemeVo draft = new TrainingSchemeVo();
        draft.setId(1L);
        draft.setName("草稿方案");
        draft.setStatus(0);
        TrainingSchemeVo approved = new TrainingSchemeVo();
        approved.setId(2L);
        approved.setName("已审方案");
        approved.setStatus(2);
        when(schemeMapper.selectTrainingSchemeById(1L)).thenReturn(draft);
        when(schemeMapper.selectTrainingSchemeById(2L)).thenReturn(approved);

        Message result = service.deleteTrainingSchemeByIds(Arrays.asList(1L, 2L));
        assertNotEquals(200, result.getCode());
        assertTrue(result.getMsg().contains("已审方案"));
        verify(schemeMapper, never()).deleteTrainingScheme(anyLong());
    }

    private static Course course(Long id, String name, String code, String type) {
        Course c = new Course();
        c.setId(id);
        c.setName(name);
        c.setCode(code);
        c.setType(type);
        return c;
    }
}
