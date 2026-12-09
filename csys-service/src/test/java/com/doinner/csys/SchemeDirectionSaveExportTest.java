package com.doinner.csys;

import com.alibaba.fastjson2.JSONArray;
import com.doinner.common.core.context.SecurityContextHolder;
import com.doinner.common.core.domain.DataTable;
import com.doinner.common.core.utils.SpringUtils;
import com.doinner.common.redis.service.RedisService;
import com.doinner.common.security.utils.DictUtils;
import com.doinner.csys.dao.*;
import com.doinner.csys.domain.StandardCultivationTarget;
import com.doinner.csys.domain.StandardMajor;
import com.doinner.csys.domain.TrainingScheme;
import com.doinner.csys.domain.vo.CollegeVo;
import com.doinner.csys.domain.vo.TrainingSchemeVo;
import com.doinner.csys.entity.csys.model.TrainingTargetModel;
import com.doinner.csys.service.CommonService;
import com.doinner.csys.service.CourseMajorSelectionService;
import com.doinner.csys.service.StandardService;
import com.doinner.csys.service.impl.TrainingServiceImpl;
import com.doinner.file.api.service.RemoteFileInfoService;
import com.doinner.system.domain.entity.SysDictData;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SchemeDirectionSaveExportTest {
    private static final String EDUCATION_LABEL = "\u672c\u79d1";
    private Object previousBeans;
    private final StandardMajorMapper majors = mock(StandardMajorMapper.class);

    @BeforeEach
    void setup() {
        SecurityContextHolder.setUserName("direction.save-export.test");
        SysDictData education = new SysDictData();
        education.setDictValue("1");
        education.setDictLabel(EDUCATION_LABEL);
        JSONArray entries = new JSONArray();
        entries.add(education);
        RedisService redis = mock(RedisService.class);
        when(redis.getCacheObject(DictUtils.getCacheKey("sys_education_level"))).thenReturn(entries);
        ConfigurableListableBeanFactory beans = mock(ConfigurableListableBeanFactory.class);
        when(beans.getBean(RedisService.class)).thenReturn(redis);
        previousBeans = ReflectionTestUtils.getField(SpringUtils.class, "beanFactory");
        ReflectionTestUtils.setField(SpringUtils.class, "beanFactory", beans);
        when(majors.selectStandardMajorById(501L)).thenReturn(major(501L, 50L));
        when(majors.selectStandardMajorById(5011L)).thenReturn(major(5011L, 501L));
        when(majors.selectStandardMajorByIds(anyList())).thenAnswer(call -> {
            List<Long> ids = call.getArgument(0);
            return ids.stream().map(id -> major(id, id >= 5000 ? 501L : 50L)).collect(Collectors.toList());
        });
    }

    @AfterEach
    void cleanup() {
        ReflectionTestUtils.setField(SpringUtils.class, "beanFactory", previousBeans);
        SecurityContextHolder.remove();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void actualWordEntryResolvesEducationBeforeCopyingSchemeWithNonemptyTargets(boolean scoped) {
        TrainingSchemeVo source = new TrainingSchemeVo();
        source.setId(9L);
        source.setName("Scheme");
        source.setPlanName("Plan");
        source.setMajorId(50L);
        source.setSubMajorIds(Arrays.asList(501L, 502L));
        source.setSubMajorNames(Arrays.asList("Profession A", "Profession B"));
        source.setDirectionIds(Arrays.asList(5011L, 5021L));
        source.setEducationLevel("1");
        assertNull(source.getEducationLevelName());

        TrainingSchemeMapper schemes = mock(TrainingSchemeMapper.class);
        when(schemes.selectTrainingSchemeById(9L)).thenReturn(source);
        TrainingServiceImpl service = service(schemes);
        ReflectionTestUtils.setField(service, "stdService", mock(StandardService.class));
        ReflectionTestUtils.setField(service, "instanceExtractMapper", mock(TeachingProgrammeInstanceExtractMapper.class));
        ReflectionTestUtils.setField(service, "trainingSchemeCourseScheduleMapper", mock(TrainingSchemeCourseScheduleMapper.class));
        ReflectionTestUtils.setField(service, "courseMapper", mock(CourseMapper.class));

        StandardCultivationTarget root = new StandardCultivationTarget();
        root.setId(1L);
        root.setParentId(-1L);
        root.setRemark("\u603b\u4f53\u76ee\u6807");
        StandardCultivationTarget child = new StandardCultivationTarget();
        child.setId(2L);
        child.setParentId(1L);
        child.setName("\u5177\u4f53\u76ee\u6807");
        StandardCultivationTargetMapper targets = mock(StandardCultivationTargetMapper.class);
        when(targets.selectCultivationTargetBySchemeId(9L)).thenReturn(Collections.singletonList(root));
        when(targets.selectStdCultivationTargetAll(1L)).thenReturn(Arrays.asList(root, child));
        ReflectionTestUtils.setField(service, "standardCultivationTargetMapper", targets);

        AtomicReference<String> documentText = new AtomicReference<>();
        CommonService files = mock(CommonService.class);
        when(files.uploadFile(any(InputStream.class), anyString(), anyString())).thenAnswer(call -> {
            try (XWPFDocument document = new XWPFDocument(call.getArgument(0, InputStream.class))) {
                documentText.set(document.getParagraphs().stream().map(p -> p.getText()).collect(Collectors.joining("\n")));
            }
            return "generated-file";
        });
        ReflectionTestUtils.setField(service, "commonService", files);
        ReflectionTestUtils.setField(service, "trainingPlanCategoryId", "test-category");
        RemoteFileInfoService remote = mock(RemoteFileInfoService.class);
        when(remote.list(any())).thenReturn(DataTable.success(Collections.emptyList()));
        ReflectionTestUtils.setField(service, "remoteFileInfoService", remote);

        TrainingSchemeVo result = assertDoesNotThrow(() -> scoped
                ? service.createTrainingPlanWord(9L, 501L, 5011L) : service.createTrainingPlanWord(9L));
        assertEquals("generated-file", result.getFileId());
        assertEquals(EDUCATION_LABEL, result.getEducationLevelName());
        String expectedIntro = new TrainingTargetModel().getFirstLevelContent()
                .replace("{pydx}", EDUCATION_LABEL)
                .replace("{subMajor}", String.join(",", source.getSubMajorNames()));
        assertTrue(documentText.get().contains(expectedIntro));
        assertTrue(documentText.get().contains(root.getRemark()));
        assertTrue(documentText.get().contains(child.getName()));
        assertFalse(documentText.get().contains("{pydx}"));
        assertEquals(Arrays.asList(501L, 502L), source.getSubMajorIds());
        assertEquals(Arrays.asList(5011L, 5021L), source.getDirectionIds());
        verify(schemes).updateTrainingSchemeFileId(result);
    }

    @Test
    void createTrainingPlanWordUsesYearAndMajorNameWhenSchemeHasSingleSubMajor() throws Exception {
        TrainingSchemeVo source = new TrainingSchemeVo();
        source.setId(19L);
        source.setName("旧方案名");
        source.setVersion("2025");
        source.setEducationLevel("1");
        source.setMajorId(100L);
        source.setSubMajorIds(Collections.singletonList(501L));
        source.setSubMajorNames(Collections.singletonList("社会学"));
        source.setDirectionIds(Collections.emptyList());

        TrainingSchemeMapper schemes = mock(TrainingSchemeMapper.class);
        when(schemes.selectTrainingSchemeById(19L)).thenReturn(source);
        when(schemes.selectTrainingSchemeCoursesById(19L)).thenReturn(Collections.emptyList());

        TrainingServiceImpl service = service(schemes);
        ReflectionTestUtils.setField(service, "stdService", mock(StandardService.class));
        ReflectionTestUtils.setField(service, "instanceExtractMapper", mock(TeachingProgrammeInstanceExtractMapper.class));
        ReflectionTestUtils.setField(service, "trainingSchemeCourseScheduleMapper", mock(TrainingSchemeCourseScheduleMapper.class));
        ReflectionTestUtils.setField(service, "courseMapper", mock(CourseMapper.class));
        ReflectionTestUtils.setField(service, "standardCultivationTargetMapper", mock(StandardCultivationTargetMapper.class));

        AtomicReference<String> uploadedFileName = new AtomicReference<>();
        AtomicReference<String> documentText = new AtomicReference<>();
        CommonService files = mock(CommonService.class);
        when(files.uploadFile(any(InputStream.class), anyString(), anyString())).thenAnswer(call -> {
            uploadedFileName.set(call.getArgument(1, String.class));
            try (XWPFDocument document = new XWPFDocument(call.getArgument(0, InputStream.class))) {
                documentText.set(document.getParagraphs().stream().map(p -> p.getText()).collect(Collectors.joining("\n")));
            }
            return "single-major-file";
        });
        ReflectionTestUtils.setField(service, "commonService", files);
        ReflectionTestUtils.setField(service, "trainingPlanCategoryId", "test-category");
        RemoteFileInfoService remote = mock(RemoteFileInfoService.class);
        when(remote.list(any())).thenReturn(DataTable.success(Collections.emptyList()));
        ReflectionTestUtils.setField(service, "remoteFileInfoService", remote);

        service.createTrainingPlanWord(19L);
        assertEquals("2025社会学专业培养方案.docx", uploadedFileName.get());
        assertTrue(documentText.get().contains("2025社会学专业培养方案"));
        assertEquals("2025社会学专业培养方案",
                ReflectionTestUtils.invokeMethod(TrainingServiceImpl.class, "buildSingleSubMajorDocumentName", "2025", "社会学专业"));
    }

    @Test
    void insertAndUpdateTrainingSchemeSyncNameWhenSingleSubMajor() {
        TrainingSchemeMapper schemes = mock(TrainingSchemeMapper.class);
        TrainingServiceImpl service = service(schemes);
        ReflectionTestUtils.setField(service, "schemeRefMajorMapper", mock(SchemeRefMajorMapper.class));

        StandardMajor sociology = new StandardMajor();
        sociology.setId(501L);
        sociology.setName("社会学");
        StandardMajorMapper majors = mock(StandardMajorMapper.class);
        when(majors.selectStandardMajorById(501L)).thenReturn(sociology);
        ReflectionTestUtils.setField(service, "standardMajorMapper", majors);

        TrainingSchemeVo createReq = new TrainingSchemeVo();
        createReq.setName("自定义旧名称");
        createReq.setVersion("2025");
        createReq.setMajorId(100L);
        createReq.setSubMajorIds(Collections.singletonList(501L));
        createReq.setDirectionIds(Collections.emptyList());
        service.insertTrainingScheme(createReq);
        assertEquals("2025社会学专业培养方案", createReq.getName());

        TrainingSchemeVo updateReq = new TrainingSchemeVo();
        updateReq.setId(9L);
        updateReq.setName("修改时的旧名称");
        updateReq.setVersion("2026");
        updateReq.setMajorId(100L);
        updateReq.setSubMajorIds(Collections.singletonList(501L));
        updateReq.setDirectionIds(Collections.emptyList());
        TrainingScheme updated = service.updateTrainingScheme(updateReq);
        assertEquals("2026社会学专业培养方案", updated.getName());

        // 学科门类为“创新拓展班”时去掉“专业”二字
        com.doinner.csys.domain.TrainingSchemeCategory innovationCategory = new com.doinner.csys.domain.TrainingSchemeCategory();
        innovationCategory.setId(88L);
        innovationCategory.setName("创新拓展班");
        TrainingSchemeCategoryMapper categoryMapper = mock(TrainingSchemeCategoryMapper.class);
        when(categoryMapper.selectTrainingSchemeCategoryById(88L)).thenReturn(innovationCategory);
        ReflectionTestUtils.setField(service, "trainingSchemeCategoryMapper", categoryMapper);

        TrainingSchemeVo innovationReq = new TrainingSchemeVo();
        innovationReq.setName("旧名称");
        innovationReq.setVersion("2026");
        innovationReq.setCategoryId(88L);
        innovationReq.setMajorId(100L);
        innovationReq.setSubMajorIds(Collections.singletonList(501L));
        innovationReq.setDirectionIds(Collections.emptyList());
        service.insertTrainingScheme(innovationReq);
        assertEquals("2026社会学培养方案", innovationReq.getName());
        assertEquals("2026社会学培养方案",
                ReflectionTestUtils.invokeMethod(TrainingServiceImpl.class, "buildSingleSubMajorDocumentName", "2026", "社会学专业", "创新拓展班"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"clear", "rename", "replace"})
    void partialUpdatePersistsDirectionsWithoutNullingStoredSchemeColumns(String change) throws Exception {
        UnpooledDataSource data = database();
        JdbcTemplate jdbc = new JdbcTemplate(data);
        Map<String, Object> before = jdbc.queryForMap("select * from t_csys_training_scheme where id=9");
        try (SqlSession session = factory(data).openSession(true)) {
            TrainingSchemeMapper schemes = session.getMapper(TrainingSchemeMapper.class);
            TrainingServiceImpl service = service(schemes);
            ReflectionTestUtils.setField(service, "schemeRefMajorMapper", session.getMapper(SchemeRefMajorMapper.class));
            TrainingSchemeVo request = new TrainingSchemeVo();
            request.setId(9L);
            if ("clear".equals(change)) request.setDirectionIds(Collections.emptyList());
            if ("rename".equals(change)) request.setName("Renamed");
            if ("replace".equals(change)) request.setDirectionIds(Collections.singletonList(5012L));
            service.updateTrainingScheme(request);

            Map<String, Object> after = jdbc.queryForMap("select * from t_csys_training_scheme where id=9");
            for (String column : before.keySet()) {
                if (Arrays.asList("LAST_MODIFIED_TIME", "LAST_MODIFIER", "DIRECTION_IDS", "NAME").contains(column.toUpperCase(Locale.ROOT))) continue;
                assertEquals(before.get(column), after.get(column), "Partial update must preserve " + column);
            }
            assertEquals("rename".equals(change) ? "Renamed" : "Original", after.get("NAME"));
            assertEquals("clear".equals(change) ? "" : "replace".equals(change) ? "5012" : "5011", after.get("DIRECTION_IDS"));
            assertEquals(Collections.singletonList(501L), jdbc.queryForList("select major_id from t_csys_scheme_ref_major where scheme_id=9", Long.class));
            session.clearCache();
            TrainingSchemeVo saved = schemes.selectTrainingSchemeById(9L);
            assertEquals(50L, saved.getMajorId());
            assertEquals("clear".equals(change) ? Collections.emptyList() : Collections.singletonList("replace".equals(change) ? 5012L : 5011L), saved.getDirectionIds());
        }
    }

    @Test
    void completeFormRetainsExistingExplicitNullClearingSemantics() throws Exception {
        UnpooledDataSource data = database();
        try (SqlSession session = factory(data).openSession(true)) {
            TrainingSchemeMapper schemes = session.getMapper(TrainingSchemeMapper.class);
            TrainingServiceImpl service = service(schemes);
            ReflectionTestUtils.setField(service, "schemeRefMajorMapper", session.getMapper(SchemeRefMajorMapper.class));
            TrainingSchemeVo complete = schemes.selectTrainingSchemeById(9L);
            complete.setStandardId(null);
            complete.setFileId(null);
            complete.setFileName(null);
            complete.setDegree(null);
            service.updateTrainingScheme(complete);
            Map<String, Object> saved = new JdbcTemplate(data).queryForMap("select * from t_csys_training_scheme where id=9");
            for (String column : Arrays.asList("STANDARD_ID", "FILE_ID", "FILE_NAME", "DEGREE")) assertNull(saved.get(column), column);
            assertEquals(50L, saved.get("MAJOR_ID"));
            assertEquals("5011", saved.get("DIRECTION_IDS"));
        }
    }

    private TrainingServiceImpl service(TrainingSchemeMapper mapper) {
        TrainingServiceImpl service = new TrainingServiceImpl();
        ReflectionTestUtils.setField(service, "trainingSchemeMapper", mapper);
        ReflectionTestUtils.setField(service, "standardMajorMapper", majors);
        ReflectionTestUtils.setField(service, "courseMajorSelectionService", new CourseMajorSelectionService(majors));
        return service;
    }

    private StandardMajor major(Long id, Long parent) {
        StandardMajor major = new StandardMajor();
        major.setId(id);
        major.setParentId(parent);
        major.setName("Name-" + id);
        return major;
    }

    private SqlSessionFactory factory(UnpooledDataSource data) throws Exception {
        Configuration config = new Configuration(new Environment("save-export", new JdbcTransactionFactory(), data));
        config.getTypeAliasRegistry().registerAlias("CollegeVo", CollegeVo.class);
        for (String name : Arrays.asList("CourseMapper", "TrainingSchemeMapper", "SchemeRefMajorMapper")) {
            try (InputStream xml = getClass().getResourceAsStream("/mapper/csys/" + name + ".xml")) {
                assertNotNull(xml);
                new XMLMapperBuilder(xml, config, name + ".xml", config.getSqlFragments()).parse();
            }
        }
        return new SqlSessionFactoryBuilder().build(config);
    }

    private UnpooledDataSource database() {
        UnpooledDataSource data = new UnpooledDataSource("org.h2.Driver", "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(data);
        jdbc.execute("create table t_csys_training_scheme(id bigint primary key,name varchar(100),plan_name varchar(100),program_name varchar(100),"
                + "major_id bigint,direction_ids varchar(4000),standard_id bigint,category_id bigint,college_id bigint,file_id varchar(100),file_name varchar(100),"
                + "class_id varchar(50),year int,create_time timestamp,creator varchar(50),last_modified_time timestamp,last_modifier varchar(50),remark varchar(100),sysflag int,"
                + "history_version varchar(50),history_version_id bigint,version varchar(50),object_type varchar(50),education varchar(50),academic_type varchar(50),"
                + "duration_type varchar(50),degree varchar(50),download_url varchar(100),preview_url varchar(100),status int,education_level varchar(50),instance_id bigint)");
        jdbc.execute("create table t_csys_scheme_ref_major(scheme_id bigint,major_id bigint)");
        jdbc.execute("create table t_csys_std_major(id bigint,name varchar(100))");
        jdbc.execute("create table t_csys_training_scheme_ref_course(scheme_id bigint,course_id bigint)");
        jdbc.execute("create table t_csys_course(id bigint,sysflag int)");
        jdbc.execute("create table t_csys_training_scheme_category(id bigint,sysflag int,url varchar(100))");
        jdbc.execute("create table t_csys_teaching_programme_instance(id bigint,name varchar(100),version varchar(50))");
        jdbc.update("insert into t_csys_training_scheme values(9,'Original','Plan','Program',50,'5011',10,20,30,'stored-file','stored.docx','1',2026,"
                + "'2026-01-01 00:00:00','original-user','2026-01-01 00:00:00','original-user','remark',0,'history',40,'version','object','education',"
                + "'academic','duration','degree','download','preview',1,'1',60)");
        jdbc.update("insert into t_csys_std_major values(501,'Profession A')");
        jdbc.update("insert into t_csys_scheme_ref_major values(9,501)");
        return data;
    }
}
