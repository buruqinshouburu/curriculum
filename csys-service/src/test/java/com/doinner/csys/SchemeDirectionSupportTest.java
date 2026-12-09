package com.doinner.csys;

import com.doinner.common.core.context.SecurityContextHolder;
import com.doinner.csys.dao.*;
import com.doinner.csys.domain.*;
import com.doinner.csys.domain.vo.*;
import com.doinner.csys.entity.csys.model.DictContent;
import com.doinner.csys.entity.csys.model.TrainingPlanModel;
import com.doinner.csys.entity.csys.model.TrainingSchemeCourseModel;
import com.doinner.csys.entity.csys.TrainingPlanGenerator;
import com.doinner.csys.entity.csys.FiveYearTrainingPlanGenerator;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.mock.web.MockHttpServletResponse;
import com.doinner.csys.permission.CoursePermissionException;
import com.doinner.csys.service.CourseMajorSelectionService;
import com.doinner.csys.service.impl.CourseServiceImpl;
import com.doinner.csys.service.impl.TrainingServiceImpl;
import com.doinner.csys.service.impl.CurriculumServiceImpl;
import com.doinner.csys.utils.CourseInvocationScope;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SchemeDirectionSupportTest {
    private final StandardMajorMapper majors = mock(StandardMajorMapper.class);
    private final CourseMajorSelectionService selections = new CourseMajorSelectionService(majors);

    @BeforeEach
    void professionalParents() {
        when(majors.selectStandardMajorById(501L)).thenReturn(major(501, 50));
        when(majors.selectStandardMajorById(502L)).thenReturn(major(502, 50));
    }

    @AfterEach
    void clearUser() { SecurityContextHolder.remove(); }

    private void property(Object bean, String name, Object value) {
        BeanWrapperImpl wrapper = new BeanWrapperImpl(bean);
        assertTrue(wrapper.isWritableProperty(name), bean.getClass().getSimpleName() + " must expose " + name);
        wrapper.setPropertyValue(name, value);
    }

    private Object property(Object bean, String name) {
        BeanWrapperImpl wrapper = new BeanWrapperImpl(bean);
        assertTrue(wrapper.isReadableProperty(name), bean.getClass().getSimpleName() + " must expose " + name);
        return wrapper.getPropertyValue(name);
    }

    private StandardMajor major(long id, long parent) {
        StandardMajor row = new StandardMajor();
        row.setId(id);
        row.setParentId(parent);
        row.setName("Name-" + id);
        return row;
    }

    private TrainingSchemeVo scheme() {
        TrainingSchemeVo scheme = new TrainingSchemeVo();
        scheme.setId(9L);
        scheme.setMajorId(50L);
        scheme.setSubMajorIds(Arrays.asList(501L, 502L));
        property(scheme, "directionIds", Arrays.asList(5011L, 5012L, 5021L));
        property(scheme, "directionList", Arrays.asList(new DirectionVo(5011L, "A", 501L), new DirectionVo(5012L, "B", 501L),
                new DirectionVo(5021L, "C", 502L)));
        return scheme;
    }

    private Course course(long id, String type, Long sub, Long direction) {
        Course course = new Course();
        course.setId(id);
        course.setSourceId(100L);
        course.setType(type);
        course.setName("course-" + id);
        course.setCourseModule(DictContent.MAJOR_COURSES_SCHEDULE);
        course.setMajorId(50L);
        course.setSubMajorId(sub);
        course.setTemplateType(2);
        course.setCourseAttr("1");
        property(course, "directionId", direction);
        return course;
    }

    @Test
    void independentFieldsSurviveSchemeConstructionAndBeanUtilsCopies() {
        TrainingSchemeVo scheme = scheme();
        assertEquals(Arrays.asList(5011L, 5012L, 5021L), property(new TrainingScheme(scheme), "directionIds"));
        CourseTemplateVo target = new CourseTemplateVo();
        property(target, "directionId", 5011L);
        Course row = course(1, "1", 501L, 5011L);
        for (Object vo : Arrays.asList(new TrainingSchemeCourseVo(), new TrainingSchemeCourseScheduleVo())) {
            BeanUtils.copyProperties(row, vo);
            assertEquals(5011L, property(vo, "directionId"));
            assertEquals(501L, property(vo, "subMajorId"));
        }
        property(new TrainingSchemeCourseSchedule(), "directionId", 5011L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "3", "4"})
    void filteringInheritsProfessionalParentButKeepsSiblingDirectionsIndependent(String type) {
        Course parent = course(1, type, 501L, null);
        Course exact = course(2, type, 501L, 5011L);
        Course sibling = course(3, type, 501L, 5012L);
        Course other = course(4, type, 502L, 5021L);
        List<Course> rows = Arrays.asList(parent, exact, sibling, other);
        assertEquals(Collections.singletonList(exact), filter(rows, 501L, 5011L));
        assertEquals(Collections.singletonList(sibling), filter(rows, 501L, 5012L));
        assertEquals(Collections.singletonList(parent), filter(rows, 501L, 5013L));
        assertEquals(Collections.singletonList(other), filter(rows, 502L, 5021L));
        assertEquals(Collections.singletonList(parent), filter(rows, null, null));
    }

    @Test
    void legacyDirectionWithoutProfessionWinsWithoutMutualSuppression() {
        Course category = course(1, "1", null, null);
        Course profession = course(2, "1", 501L, null);
        Course direction = course(3, "1", null, 5011L);
        assertEquals(Collections.singletonList(direction), filter(Arrays.asList(category, profession, direction), 501L, 5011L));
        assertEquals(Collections.singletonList(profession), filter(Arrays.asList(category, profession, direction), 501L, 5012L));
    }

    @Test
    void professionOnlyFilteringAndWordExcludeRevokedDirections() {
        Course parent = course(1, "1", null, null);
        Course revoked = course(2, "1", 501L, 5011L);
        assertEquals(Collections.singletonList(parent), CourseInvocationScope.forDirection(Arrays.asList(parent, revoked), 501L, 50L));
        TrainingSchemeVo scheme = scheme();
        scheme.setDirectionIds(Collections.emptyList());
        TrainingPlanModel model = new TrainingPlanModel(Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Arrays.asList(parent, revoked), Collections.emptyList(), scheme);
        assertTrue(model.getMajorCourses().stream().noneMatch(c -> Objects.equals(c.getDirectionId(), 5011L)));
    }

    @SuppressWarnings("unchecked")
    private List<Course> filter(List<Course> courses, Long sub, Long direction) {
        return ReflectionTestUtils.invokeMethod(CourseInvocationScope.class, "forDirection", courses, sub, direction, 50L);
    }

    @Test
    void trainingRemainsSchemeWideInDirectionFiltering() {
        Course training = course(1, "2", null, null);
        assertEquals(Collections.singletonList(training), filter(Collections.singletonList(training), 501L, 5011L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "4"})
    void invocationConflictsAreHierarchicalNotSiblingWide(String type) {
        CourseServiceImpl service = new CourseServiceImpl();
        Course child = course(2, type, 501L, 5011L);
        CourseTemplateVo target = new CourseTemplateVo();
        target.setMajorId(50L);
        target.setSubMajorId(501L);
        target.setCourseModule(DictContent.MAJOR_COURSES_SCHEDULE);
        property(target, "directionId", 5012L);
        assertFalse(Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(service, "isCourseAlreadyInvoked", 100L,
                Collections.singletonList(child), target)));
        property(target, "directionId", 5011L);
        assertTrue(Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(service, "isCourseAlreadyInvoked", 100L,
                Collections.singletonList(child), target)));
        property(target, "directionId", null);
        assertTrue(Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(service, "isCourseAlreadyInvoked", 100L,
                Collections.singletonList(child), target)));
        target.setSubMajorId(502L);
        assertFalse(Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(service, "isCourseAlreadyInvoked", 100L,
                Collections.singletonList(child), target)));
        target.setSubMajorId(501L);
        property(target, "directionId", 5012L);
        assertTrue(Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(service, "isCourseAlreadyInvoked", 100L,
                Collections.singletonList(course(1, type, 501L, null)), target)));
    }

    @Test
    void schemeRejectsDirectionsOutsideSelectedProfessionBeforeAnyWrite() {
        TrainingServiceImpl service = trainingService();
        TrainingSchemeVo input = scheme();
        when(majors.selectStandardMajorByIds(anyList())).thenReturn(Arrays.asList(major(5011, 501), major(5012, 501), major(5021, 999)));
        assertThrows(CoursePermissionException.class, () -> service.insertTrainingScheme(input));
        assertThrows(CoursePermissionException.class, () -> service.updateTrainingScheme(input));
        verifyNoInteractions(ReflectionTestUtils.getField(service, "trainingSchemeMapper"));
    }

    @Test
    void directionLookupReturnsIdsNamesAndParentsInSelectionOrder() {
        TrainingServiceImpl service = trainingService();
        TrainingSchemeMapper mapper = (TrainingSchemeMapper) ReflectionTestUtils.getField(service, "trainingSchemeMapper");
        TrainingSchemeVo input = scheme();
        when(mapper.selectTrainingSchemeById(9L)).thenReturn(input);
        when(majors.selectStandardMajorByIds(anyList())).thenReturn(Arrays.asList(major(5021, 502), major(5012, 501), major(5011, 501)));
        TrainingSchemeVo detail = service.selectTrainingSchemeById(9L);
        assertEquals(Arrays.asList("Name-5011", "Name-5012", "Name-5021"), property(detail, "directionNames"));
        List<?> options = (List<?>) property(detail, "directionList");
        assertEquals(3, options.size());
        assertEquals(501L, property(options.get(0), "parentId"));
        assertEquals(5011L, property(options.get(0), "id"));
    }

    @Test
    void invocationRequiresSelectedDirectionAndItsRequestedProfessionalParent() {
        TrainingSchemeVo scheme = scheme();
        when(majors.selectStandardMajorById(5011L)).thenReturn(major(5011, 501));
        assertDoesNotThrow(() -> ReflectionTestUtils.invokeMethod(selections, "validateDirection", scheme, 501L, 5011L));
        assertThrows(CoursePermissionException.class, () -> ReflectionTestUtils.invokeMethod(selections, "validateDirection", scheme, 502L, 5011L));
        assertThrows(CoursePermissionException.class, () -> ReflectionTestUtils.invokeMethod(selections, "validateDirection", scheme, null, 5011L));
        assertThrows(CoursePermissionException.class, () -> ReflectionTestUtils.invokeMethod(selections, "validateDirection", scheme, 501L, 5999L));
    }

    @Test
    void sourceApplicabilityIsNotRewrittenWhenCopyingNewDirection() {
        CourseServiceImpl service = new CourseServiceImpl();
        ReflectionTestUtils.setField(service, "standardMajorMapper", majors);
        Course source = course(100, "1", 999L, null);
        source.setMajorIds(Arrays.asList(80L, 90L));
        source.setSubMajorIds(Arrays.asList(801L, 901L));
        CourseTemplateVo target = new CourseTemplateVo();
        target.setMajorId(50L);
        target.setSubMajorId(501L);
        property(target, "directionId", 5011L);
        SecurityContextHolder.setUserName("direction.test");
        Course copy = ReflectionTestUtils.invokeMethod(service, "copyCourse", scheme(), source, target);
        assertEquals(5011L, property(copy, "directionId"));
        assertEquals(501L, copy.getSubMajorId());
        assertEquals(Arrays.asList(80L, 90L), source.getMajorIds());
        assertEquals(Arrays.asList(801L, 901L), source.getSubMajorIds());
        assertNull(property(source, "directionId"));
    }

    @Test
    void sourceCourseCannotAcceptInvocationDirectionOnEdit() {
        CurriculumServiceImpl service = new CurriculumServiceImpl();
        CourseVo stored = new CourseVo();
        stored.setId(100L);
        CourseVo edit = new CourseVo();
        edit.setId(100L);
        property(edit, "directionId", 5011L);
        assertThrows(CoursePermissionException.class, () -> ReflectionTestUtils.invokeMethod(service, "validateInvocationSelection", edit, stored));
    }

    @Test
    void listsRejectDirectionFromWrongProfessionalParentBeforeReadingCourses() {
        CurriculumServiceImpl service = new CurriculumServiceImpl();
        TrainingSchemeMapper schemes = mock(TrainingSchemeMapper.class);
        ReflectionTestUtils.setField(service, "trainingSchemeMapper", schemes);
        ReflectionTestUtils.setField(service, "courseMajorSelectionService", selections);
        TrainingSchemeVo input = scheme();
        when(schemes.selectTrainingSchemeById(9L)).thenReturn(input);
        when(majors.selectStandardMajorById(5011L)).thenReturn(major(5011, 501));
        CourseVo query = new CourseVo();
        query.setSchemeId(9L);
        query.setSubMajorId(502L);
        property(query, "directionId", 5011L);
        assertThrows(CoursePermissionException.class, () -> service.listSchemeCourse(query));
        TrainingCourseVo check = new TrainingCourseVo();
        check.setSchemeId(9L);
        check.setSubMajorId(502L);
        property(check, "directionId", 5011L);
        assertThrows(CoursePermissionException.class, () -> service.checkSchemeCourse(check));
    }

    @Test
    void newDirectionWordDoesNotDuplicateSchemeWideTraining() {
        Course training = course(1, "2", null, null);
        TrainingPlanModel model = new TrainingPlanModel(Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Collections.singletonList(training), Collections.emptyList(), scheme());
        assertEquals(1, model.getTrainingSubjectCourses().size());
        assertNull(property(model.getTrainingSubjectCourses().get(0), "directionId"));
    }

    @Test
    void wordExpandsDirectionsUnderTheirOwnParentsAndReusesParentSchedule() {
        TrainingSchemeVo scheme = scheme();
        Course parent = course(1, "1", 501L, null);
        Course exact = course(2, "1", 502L, 5021L);
        TrainingSchemeCourseScheduleVo schedule = new TrainingSchemeCourseScheduleVo();
        schedule.setCourseId(1L);
        schedule.setTerm(2);
        schedule.setTeachHours(12.0);
        TrainingPlanModel model = new TrainingPlanModel(Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Arrays.asList(parent, exact), Collections.singletonList(schedule), scheme);
        List<TrainingSchemeCourseModel> rows = model.getMajorCourses();
        assertEquals(3, rows.size());
        assertEquals(Arrays.asList(5011L, 5012L, 5021L), rows.stream().map(row -> property(row, "directionId")).collect(Collectors.toList()));
        assertEquals(12.0, rows.get(0).getTermHoursMap().get(2));
        assertEquals(12.0, rows.get(1).getTermHoursMap().get(2));
        assertNull(property(parent, "directionId"));
    }

    @Test
    void actualSqlFilterUsesDirectionAndParentAndKeepsTrainingGlobal() throws Exception {
        UnpooledDataSource source = new UnpooledDataSource("org.h2.Driver", "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        Configuration config = config(source);
        String query = "<!DOCTYPE mapper PUBLIC '-//mybatis.org//DTD Mapper 3.0//EN' 'http://mybatis.org/dtd/mybatis-3-mapper.dtd'>"
                + "<mapper namespace='directionTest'><select id='filter' resultType='long'>select c.id from t_csys_course c join t_csys_training_scheme_ref_course ref on ref.course_id=c.id where ref.scheme_id=9 "
                + "<include refid='com.doinner.csys.dao.CourseMapper.invokedDirectionFilter'><property name='directionParameter' value='subMajorId'/>"
                + "<property name='schemeExpression' value='9'/></include> order by c.id</select></mapper>";
        try (InputStream xml = new ByteArrayInputStream(query.getBytes(StandardCharsets.UTF_8))) {
            new XMLMapperBuilder(xml, config, "directionTest.xml", config.getSqlFragments()).parse();
        }
        try (SqlSession session = new SqlSessionFactoryBuilder().build(config).openSession(true)) {
            JdbcTemplate jdbc = new JdbcTemplate(source);
            jdbc.execute("create table t_csys_course(id bigint,source_id bigint,major_id bigint,sub_major_id bigint,direction_id bigint,invocation_sub_major_ids varchar(4000),type varchar(10),course_module varchar(50),course_module_children varchar(50),location varchar(50),program_level varchar(50))");
            jdbc.execute("create table t_csys_training_scheme_ref_course(scheme_id bigint,course_id bigint)");
            jdbc.execute("create table t_csys_std_major(id bigint,parent_id bigint)");
            jdbc.execute("insert into t_csys_std_major values(501,50),(502,50),(5011,501),(5012,501),(5021,502)");
            jdbc.execute("insert into t_csys_course values(1,100,50,501,null,null,'1','69a7f33c2dc370362ef3ee70',null,null,null),(2,100,50,501,5011,null,'1','69a7f33c2dc370362ef3ee70',null,null,null),(3,100,50,502,5021,null,'1','69a7f33c2dc370362ef3ee70',null,null,null),(4,200,null,null,null,null,'2',null,null,null,null)");
            jdbc.execute("insert into t_csys_training_scheme_ref_course values(9,1),(9,2),(9,3),(9,4)");
            Map<String, Object> params = new HashMap<>();
            params.put("subMajorId", 501L);
            params.put("directionId", 5011L);
            assertEquals(Arrays.asList(2L, 4L), session.selectList("directionTest.filter", params));
            params.put("directionId", 5012L);
            assertEquals(Arrays.asList(1L, 4L), session.selectList("directionTest.filter", params));
            params.put("subMajorId", 502L);
            params.put("directionId", 5021L);
            assertEquals(Arrays.asList(3L, 4L), session.selectList("directionTest.filter", params));
            jdbc.execute("insert into t_csys_course values(5,100,50,null,5011,null,'1','69a7f33c2dc370362ef3ee70',null,null,null)");
            jdbc.execute("insert into t_csys_training_scheme_ref_course values(9,5)");
            jdbc.execute("delete from t_csys_training_scheme_ref_course where course_id = 2");
            session.clearCache();
            params.put("subMajorId", 501L);
            params.put("directionId", 5011L);
            assertEquals(Arrays.asList(4L, 5L), session.selectList("directionTest.filter", params));
            params.put("directionId", null);
            assertEquals(Arrays.asList(1L, 4L), session.selectList("directionTest.filter", params));
        }
    }

    @Test
    void mapperWritesAndReadsSeparateSchemeDirectionsAndCourseDirection() throws Exception {
        Configuration config = config(null);
        TrainingScheme entity = new TrainingScheme(scheme());
        String insert = config.getMappedStatement("com.doinner.csys.dao.TrainingSchemeMapper.insertTrainingScheme").getBoundSql(entity).getSql();
        assertTrue(insert.contains("direction_ids"));
        property(entity, "directionIds", Collections.emptyList());
        assertTrue(config.getMappedStatement("com.doinner.csys.dao.TrainingSchemeMapper.updateTrainingScheme").getBoundSql(entity).getSql().contains("direction_ids"));
        Course copy = course(1, "1", 501L, 5011L);
        String sql = config.getMappedStatement("com.doinner.csys.dao.CourseMapper.insertCourseList")
                .getBoundSql(Collections.singletonMap("courseList", Collections.singletonList(copy))).getSql();
        assertTrue(sql.contains("direction_id"));
        for (String map : Arrays.asList("CourseResult", "CourseVoResult")) {
            assertTrue(config.getResultMap("com.doinner.csys.dao.CourseMapper." + map).getResultMappings().stream()
                    .anyMatch(m -> "directionId".equals(m.getProperty())));
        }
        TrainingSchemeCourseSchedule schedule = new TrainingSchemeCourseSchedule();
        schedule.setTeachHours(6.0);
        assertTrue(config.getMappedStatement("com.doinner.csys.dao.TrainingSchemeCourseScheduleMapper.insertTrainingSchemeCourseSchedule")
                .getBoundSql(schedule).getParameterMappings().stream().anyMatch(m -> "teachHours".equals(m.getProperty())));
    }

    @Test
    void scheduleWriteValidatesRequestedDirectionWithoutSplittingInheritedCourse() {
        TrainingServiceImpl service = trainingService();
        TrainingSchemeMapper schemes = (TrainingSchemeMapper) ReflectionTestUtils.getField(service, "trainingSchemeMapper");
        when(schemes.selectTrainingSchemeById(9L)).thenReturn(scheme());
        when(majors.selectStandardMajorById(5011L)).thenReturn(major(5011, 501));
        TrainingSchemeCourseScheduleMapper schedules = mock(TrainingSchemeCourseScheduleMapper.class);
        TrainingSchemeCourseSchedule stored = new TrainingSchemeCourseSchedule();
        stored.setId(10L);
        stored.setSchemeId(9L);
        stored.setCourseId(1L);
        when(schedules.selectTrainingSchemeCourseScheduleById(10L)).thenReturn(stored);
        ReflectionTestUtils.setField(service, "trainingSchemeCourseScheduleMapper", schedules);
        CourseMapper courses = mock(CourseMapper.class);
        CourseVo parent = new CourseVo();
        BeanUtils.copyProperties(course(1, "1", 501L, null), parent);
        when(courses.selectCourseById(1L)).thenReturn(parent);
        ReflectionTestUtils.setField(service, "courseMapper", courses);
        TrainingSchemeRefCourseMapper refs = mock(TrainingSchemeRefCourseMapper.class);
        TrainingSchemeRefCourse ref = new TrainingSchemeRefCourse();
        ref.setSchemeId(9L);
        ref.setCourseId(1L);
        when(refs.selectTrainingSchemeRefCourseList(any())).thenReturn(Collections.singletonList(ref));
        ReflectionTestUtils.setField(service, "trainingSchemeRefCourseMapper", refs);
        TrainingSchemeCourseSchedule edit = new TrainingSchemeCourseSchedule();
        BeanUtils.copyProperties(stored, edit);
        edit.setSubMajorId(502L);
        edit.setDirectionId(5011L);
        assertThrows(CoursePermissionException.class, () -> service.updateTrainingSchemeCourseSchedule(edit));
        verify(schedules, never()).updateTrainingSchemeCourseSchedule(any());
        edit.setSubMajorId(501L);
        assertEquals(10L, service.updateTrainingSchemeCourseSchedule(edit).getId(), "Inherited schedules remain shared by courseId");
        verify(schedules).updateTrainingSchemeCourseSchedule(edit);
    }

    @Test
    void wordScopeEntryRejectsInvalidDirectionBeforeGeneratingAnything() {
        TrainingServiceImpl service = trainingService();
        TrainingSchemeMapper schemes = (TrainingSchemeMapper) ReflectionTestUtils.getField(service, "trainingSchemeMapper");
        when(schemes.selectTrainingSchemeById(9L)).thenReturn(scheme());
        when(majors.selectStandardMajorById(5011L)).thenReturn(major(5011, 501));
        assertThrows(CoursePermissionException.class, () -> ReflectionTestUtils.invokeMethod(service, "createTrainingPlanWord", 9L, 502L, 5011L));
    }

    @Test
    void sourceInsertCannotPersistInvocationDirection() {
        CurriculumServiceImpl service = new CurriculumServiceImpl();
        ReflectionTestUtils.setField(service, "courseMajorSelectionService", selections);
        CourseVo source = new CourseVo();
        source.setDirectionId(5011L);
        assertThrows(CoursePermissionException.class, () -> service.insertCourse(source));
    }

    @Test
    void allSchemeQueriesHideRevokedDirectionRowsBeforePagination() throws Exception {
        Configuration config = config(null);
        CourseVo query = new CourseVo();
        query.setSchemeId(9L);
        assertTrue(config.getMappedStatement("com.doinner.csys.dao.CourseMapper.selectSchemeCourseList").getBoundSql(query).getSql().contains("active_scheme.direction_ids"));
        TrainingSchemeCourseSchedule schedule = new TrainingSchemeCourseSchedule();
        schedule.setSchemeId(9L);
        assertTrue(config.getMappedStatement("com.doinner.csys.dao.TrainingSchemeCourseScheduleMapper.selectTrainingSchemeCourseScheduleList").getBoundSql(schedule).getSql().contains("active_scheme.direction_ids"));
        assertTrue(config.getMappedStatement("com.doinner.csys.dao.TrainingSchemeMapper.selectTrainingSchemeCoursesById").getBoundSql(9L).getSql().contains("active_scheme.direction_ids"));
    }

    @Test
    void partialSchemeUpdatePreservesProfessionReferencesAndDirections() {
        TrainingServiceImpl service = trainingService();
        TrainingSchemeMapper mapper = (TrainingSchemeMapper) ReflectionTestUtils.getField(service, "trainingSchemeMapper");
        when(mapper.selectTrainingSchemeById(9L)).thenReturn(scheme());
        when(majors.selectStandardMajorByIds(anyList())).thenReturn(Arrays.asList(major(5011, 501), major(5012, 501), major(5021, 502)));
        TrainingSchemeVo partial = new TrainingSchemeVo();
        partial.setId(9L);
        partial.setName("Renamed");
        TrainingScheme saved = assertDoesNotThrow(() -> service.updateTrainingScheme(partial));
        assertEquals(Arrays.asList(5011L, 5012L, 5021L), saved.getDirectionIds());
        SchemeRefMajorMapper refs = (SchemeRefMajorMapper) ReflectionTestUtils.getField(service, "schemeRefMajorMapper");
        verifyNoInteractions(refs);
        TrainingSchemeVo clear = new TrainingSchemeVo();
        clear.setId(9L);
        clear.setDirectionIds(Collections.emptyList());
        assertEquals(Collections.emptyList(), service.updateTrainingScheme(clear).getDirectionIds());
    }

    @Test
    void entitySchemeUpdateChecksChangedProfessionalAndCategoryAgainstRetainedDirections() {
        TrainingServiceImpl service = trainingService();
        TrainingSchemeMapper mapper = (TrainingSchemeMapper) ReflectionTestUtils.getField(service, "trainingSchemeMapper");
        when(mapper.selectTrainingSchemeById(9L)).thenReturn(scheme());
        when(majors.selectStandardMajorByIds(anyList())).thenReturn(Arrays.asList(major(5011, 501), major(5012, 501), major(5021, 502)));
        TrainingScheme changed = new TrainingScheme();
        changed.setId(9L);
        changed.setSubMajorId(999L);
        assertThrows(CoursePermissionException.class, () -> service.updateTrainingScheme(changed));
        changed.setSubMajorId(null);
        changed.setMajorId(99L);
        assertThrows(CoursePermissionException.class, () -> service.updateTrainingScheme(changed));
        verify(mapper, never()).updateTrainingScheme(any());
    }

    @Test
    void sameNamedDirectionsRemainSeparateWordGroupsInFourAndFiveYearDocuments() throws Exception {
        TrainingSchemeVo scheme = scheme();
        scheme.setDirectionIds(Arrays.asList(5011L, 5021L));
        scheme.setDirectionList(Arrays.asList(new DirectionVo(5011L, "Same", 501L), new DirectionVo(5021L, "Same", 502L)));
        TrainingPlanModel model = new TrainingPlanModel(Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Arrays.asList(course(1, "1", 501L, null), course(2, "1", 502L, null)), Collections.emptyList(), scheme);
        for (TrainingPlanGenerator generator : Arrays.asList(new TrainingPlanGenerator(), new FiveYearTrainingPlanGenerator())) {
            try (XWPFDocument document = new XWPFDocument()) {
                XWPFTable table = ReflectionTestUtils.invokeMethod(generator, "majorCoursesTable", document, "Courses", model.getMajorCourses());
                assertEquals(7, table.getNumberOfRows(), "Each direction ID needs its own subtotal even when names match");
                assertEquals("Same", table.getRow(3).getCell(0).getText());
                assertEquals("Same", table.getRow(5).getCell(0).getText());
            }
        }
    }

    @Test
    void mixedSchemeWordRetainsProfessionalFallbackAlongsideDirections() {
        TrainingSchemeVo scheme = scheme();
        scheme.setDirectionIds(Arrays.asList(5011L, 5012L));
        TrainingPlanModel model = new TrainingPlanModel(Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Arrays.asList(course(1, "1", 501L, null), course(2, "1", 502L, null)), Collections.emptyList(), scheme);
        assertEquals(Arrays.asList(5011L, 5012L, null), model.getMajorCourses().stream().map(TrainingSchemeCourseModel::getDirectionId).collect(Collectors.toList()));
        assertEquals(Arrays.asList(501L, 501L, 502L), model.getMajorCourses().stream().map(TrainingSchemeCourseModel::getSubmajorId).collect(Collectors.toList()));
    }

    @Test
    void removedDirectionsDoNotBlockNewParentInvocations() {
        Course parent = course(1, "1", 501L, null);
        Course removed = course(2, "1", 501L, 5011L);
        Course training = course(3, "2", null, 5011L);
        List<Course> active = ReflectionTestUtils.invokeMethod(CourseInvocationScope.class, "forSchemeDirections",
                Arrays.asList(parent, removed, training), Collections.emptyList());
        assertEquals(Arrays.asList(parent, training), active);
    }

    @Test
    void legacyTemplateEndpointsCannotSilentlyDropDirectionScope() {
        CurriculumServiceImpl service = new CurriculumServiceImpl();
        CourseTemplateVo input = new CourseTemplateVo();
        input.setDirectionId(5011L);
        assertThrows(CoursePermissionException.class, () -> service.insertCourseByTemplate_new(input));
        assertThrows(CoursePermissionException.class, () -> service.insertCourseByTemplate(input));
    }

    @Test
    void xlsxDirectionExportSelectsExactSiblingAndRetainsGlobalTraining() throws Exception {
        TrainingServiceImpl service = trainingService();
        TrainingSchemeMapper schemes = (TrainingSchemeMapper) ReflectionTestUtils.getField(service, "trainingSchemeMapper");
        when(schemes.selectTrainingSchemeById(9L)).thenReturn(scheme());
        TrainingSchemeCourseVo bound = new TrainingSchemeCourseVo();
        bound.setId(1L);
        when(schemes.selectTrainingSchemeCoursesById(9L)).thenReturn(Collections.singletonList(bound));
        when(majors.selectStandardMajorById(5011L)).thenReturn(major(5011, 501));
        CourseMapper courses = mock(CourseMapper.class);
        when(courses.selectCoursesByIds(anyList())).thenReturn(Arrays.asList(course(1, "1", 501L, null),
                course(2, "1", 501L, 5011L), course(3, "1", 501L, 5012L), course(4, "2", null, null)));
        ReflectionTestUtils.setField(service, "courseMapper", courses);
        MockHttpServletResponse response = new MockHttpServletResponse();
        service.exportTrainingCourse(response, 9L, 501L, 5011L);
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(response.getContentAsByteArray()))) {
            List<String> cells = new ArrayList<>();
            workbook.getSheetAt(0).forEach(row -> row.forEach(cell -> cells.add(cell.toString())));
            assertTrue(cells.contains("course-2"));
            assertTrue(cells.contains("course-4"));
            assertFalse(cells.contains("course-1"));
            assertFalse(cells.contains("course-3"));
        }
    }

    @Test
    void actualSchemeMapperRoundTripsDirectionsAndExplicitlyClearsWithoutTouchingProfession() throws Exception {
        UnpooledDataSource source = new UnpooledDataSource("org.h2.Driver", "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        Configuration config = config(source);
        String xml = "<!DOCTYPE mapper PUBLIC '-//mybatis.org//DTD Mapper 3.0//EN' 'http://mybatis.org/dtd/mybatis-3-mapper.dtd'>"
                + "<mapper namespace='schemeRoundTrip'><select id='read' resultMap='com.doinner.csys.dao.TrainingSchemeMapper.TrainingSchemeResult'>select * from t_csys_training_scheme where id=9</select></mapper>";
        new XMLMapperBuilder(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), config, "schemeRoundTrip.xml", config.getSqlFragments()).parse();
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.execute("create table t_csys_training_scheme(id bigint primary key,major_id bigint,direction_ids varchar(4000),name varchar(50),"
                + "standard_id bigint,file_id varchar(50),history_version varchar(50),version varchar(50),object_type varchar(50),education varchar(50),"
                + "academic_type varchar(50),duration_type varchar(50),degree varchar(50),file_name varchar(50))");
        try (SqlSession session = new SqlSessionFactoryBuilder().build(config).openSession(true)) {
            TrainingSchemeMapper mapper = session.getMapper(TrainingSchemeMapper.class);
            TrainingScheme row = new TrainingScheme(scheme());
            mapper.insertTrainingScheme(row);
            TrainingScheme stored = session.selectOne("schemeRoundTrip.read");
            assertEquals(Arrays.asList(5011L, 5012L, 5021L), stored.getDirectionIds());
            row.setDirectionIds(Collections.emptyList());
            mapper.updateTrainingScheme(row);
            stored = session.selectOne("schemeRoundTrip.read");
            assertEquals(Collections.emptyList(), stored.getDirectionIds());
            assertEquals(50L, stored.getMajorId());
        }
    }

    private Configuration config(UnpooledDataSource source) throws Exception {
        Configuration config = source == null ? new Configuration() : new Configuration(new Environment("directions", new JdbcTransactionFactory(), source));
        config.getTypeAliasRegistry().registerAlias("CollegeVo", CollegeVo.class);
        for (String name : Arrays.asList("CourseMapper", "TrainingSchemeMapper", "TrainingSchemeCourseScheduleMapper")) {
            try (InputStream xml = getClass().getResourceAsStream("/mapper/csys/" + name + ".xml")) {
                assertNotNull(xml);
                new XMLMapperBuilder(xml, config, name + ".xml", config.getSqlFragments()).parse();
            }
        }
        return config;
    }

    private TrainingServiceImpl trainingService() {
        TrainingServiceImpl service = new TrainingServiceImpl();
        ReflectionTestUtils.setField(service, "trainingSchemeMapper", mock(TrainingSchemeMapper.class));
        ReflectionTestUtils.setField(service, "schemeDetailMapper", mock(SchemeDetailMapper.class));
        ReflectionTestUtils.setField(service, "schemeRefMajorMapper", mock(SchemeRefMajorMapper.class));
        ReflectionTestUtils.setField(service, "standardMajorMapper", majors);
        ReflectionTestUtils.setField(service, "courseMajorSelectionService", selections);
        return service;
    }
}
