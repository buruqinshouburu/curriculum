package com.doinner.csys;

import com.doinner.csys.domain.Course;
import com.doinner.csys.domain.vo.CollegeVo;
import com.doinner.csys.entity.csys.model.DictContent;
import com.doinner.csys.utils.CourseInvocationScope;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SchemeDirectionGlobalCourseTest {
    @Test
    void globalLegacyCoursesKeepTheirProfessionalVisibilityInsideDirections() throws Exception {
        for (String module : Arrays.asList("public-basic", "discipline-foundation", DictContent.MILITARY_VOCATIONAL_EDUCATION)) {
            Course global = course(1, module, null, null);
            Course otherProfession = course(2, module, 502L, null);
            Course restricted = course(3, DictContent.MAJOR_COURSES_SCHEDULE, null, null);
            check(Arrays.asList(global, otherProfession, restricted), 5011L, Collections.singletonList(1L));
        }
    }

    @Test
    void exactDirectionOverridesGlobalSourceWithoutHidingItFromSibling() throws Exception {
        List<Course> courses = Arrays.asList(course(1, "public-basic", null, null), course(2, "public-basic", null, 5011L));
        check(courses, 5011L, Collections.singletonList(2L));
        check(courses, 5012L, Collections.singletonList(1L));
    }

    private Course course(long id, String module, Long profession, Long direction) {
        Course course = new Course();
        course.setId(id);
        course.setSourceId(100L);
        course.setType("1");
        course.setMajorId(999L);
        course.setSubMajorId(profession);
        course.setDirectionId(direction);
        course.setCourseModule(module);
        return course;
    }

    private void check(List<Course> courses, Long directionId, List<Long> expected) throws Exception {
        assertEquals(expected, CourseInvocationScope.forDirection(courses, 501L, directionId, 50L).stream()
                .map(Course::getId).collect(Collectors.toList()));
        UnpooledDataSource source = new UnpooledDataSource("org.h2.Driver", "jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        Configuration config = new Configuration(new Environment("global", new JdbcTransactionFactory(), source));
        config.getTypeAliasRegistry().registerAlias("CollegeVo", CollegeVo.class);
        try (InputStream xml = getClass().getResourceAsStream("/mapper/csys/CourseMapper.xml")) {
            new XMLMapperBuilder(xml, config, "CourseMapper.xml", config.getSqlFragments()).parse();
        }
        String query = "<!DOCTYPE mapper PUBLIC '-//mybatis.org//DTD Mapper 3.0//EN' 'http://mybatis.org/dtd/mybatis-3-mapper.dtd'>"
                + "<mapper namespace='globalCourse'><select id='filter' resultType='long'>select c.id from t_csys_course c "
                + "join t_csys_training_scheme_ref_course ref on ref.course_id=c.id where ref.scheme_id=9 "
                + "<include refid='com.doinner.csys.dao.CourseMapper.invokedDirectionFilter'><property name='directionParameter' value='subMajorId'/>"
                + "<property name='schemeExpression' value='9'/></include> order by c.id</select></mapper>";
        new XMLMapperBuilder(new ByteArrayInputStream(query.getBytes(StandardCharsets.UTF_8)), config,
                "globalCourse.xml", config.getSqlFragments()).parse();
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.execute("create table t_csys_course(id bigint,source_id bigint,major_id bigint,sub_major_id bigint,direction_id bigint,"
                + "invocation_sub_major_ids varchar(4000),type varchar(10),course_module varchar(50),course_module_children varchar(50),location varchar(50),program_level varchar(50))");
        jdbc.execute("create table t_csys_training_scheme_ref_course(scheme_id bigint,course_id bigint)");
        jdbc.execute("create table t_csys_std_major(id bigint,parent_id bigint)");
        jdbc.execute("insert into t_csys_std_major values(501,50),(502,50),(5011,501),(5012,501)");
        for (Course course : courses) {
            jdbc.update("insert into t_csys_course values(?,?,?,?,?,null,?,?,null,null,null)", course.getId(), course.getSourceId(),
                    course.getMajorId(), course.getSubMajorId(), course.getDirectionId(), course.getType(), course.getCourseModule());
            jdbc.update("insert into t_csys_training_scheme_ref_course values(9,?)", course.getId());
        }
        Map<String, Object> params = new HashMap<>();
        params.put("subMajorId", 501L);
        params.put("directionId", directionId);
        try (SqlSession session = new SqlSessionFactoryBuilder().build(config).openSession(true)) {
            assertEquals(expected, session.selectList("globalCourse.filter", params));
        }
    }
}
