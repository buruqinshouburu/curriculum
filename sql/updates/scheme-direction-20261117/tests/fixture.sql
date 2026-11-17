-- 隔离验证库的最小业务结构；禁止对实际业务库执行本文件。
CREATE TABLE t_csys_training_scheme (
 id BIGINT PRIMARY KEY, name VARCHAR(100), version VARCHAR(20), college_id BIGINT,
 education_level VARCHAR(10), major_id BIGINT, sub_major_id BIGINT, instance_id BIGINT,
 category_id BIGINT, sysflag INT
);
CREATE TABLE t_csys_scheme_ref_major (scheme_id BIGINT, major_id BIGINT);
CREATE TABLE t_csys_std_major (id BIGINT PRIMARY KEY, code VARCHAR(50), name VARCHAR(100), sysflag INT, parent_id BIGINT DEFAULT 100);
CREATE TABLE t_csys_training_scheme_ref_course (scheme_id BIGINT, course_id BIGINT);
CREATE TABLE t_csys_course (
 id BIGINT PRIMARY KEY, code VARCHAR(50), name VARCHAR(100), college_id BIGINT,
 type INT, course_attr VARCHAR(10), course_Module VARCHAR(100), course_Module_Children VARCHAR(100),
 major_id BIGINT, sub_major_id BIGINT, invocation_sub_major_ids VARCHAR(200), source_id BIGINT,
 location VARCHAR(100), program_Level VARCHAR(100), teach_hours DECIMAL(12,4),
 practice_hours DECIMAL(12,4), time_Week DECIMAL(12,4), unit VARCHAR(10),
 exa_Method VARCHAR(20), examine_hours DECIMAL(12,4), other_hours DECIMAL(12,4), sysflag INT DEFAULT 0
);
CREATE TABLE sys_dept (dept_id BIGINT PRIMARY KEY, dept_name VARCHAR(100));
CREATE TABLE sys_dict_data (dict_type VARCHAR(100), dict_value VARCHAR(100), dict_label VARCHAR(100));
CREATE TABLE t_csys_teaching_programme_instance_extract (
 id BIGINT, instance_Id BIGINT, total_Credit VARCHAR(100), category_Id BIGINT, sysflag INT
);
CREATE TABLE t_csys_teaching_programme_instance_ex_ref_major (extract_id BIGINT, major_id BIGINT);
CREATE TABLE t_csys_training_scheme_course_schedule (
 scheme_id BIGINT, course_id BIGINT, term INT, teach_hours DECIMAL(12,4), practice_hours DECIMAL(12,4), sysflag INT, checked INT
);
-- 仅代表外部换算视图的输入输出契约；不冒充目标环境真实换算实现。
CREATE TABLE fixture_time_credit (course_id BIGINT PRIMARY KEY, hours DECIMAL(12,4), weeks DECIMAL(12,4), credits DECIMAL(12,4), unit_name VARCHAR(30));
CREATE VIEW v_csys_course_time_credit AS SELECT * FROM fixture_time_credit;
INSERT INTO t_csys_training_scheme VALUES
 (1,'双方向方案','2026',1,'1',100,99,1,1,0),
 (2,'旧方向方案','2026',1,'1',200,21,2,1,0),
 (3,'未设方向方案','2026',1,'1',300,NULL,3,1,0),
 (4,'军士双方向','2026',1,'3',400,NULL,4,1,0),
 (5,'空方向方案','2026',1,'1',500,NULL,5,1,0),
 (6,'删除方案','2026',1,'1',600,NULL,6,1,2);
INSERT INTO t_csys_std_major (id,code,name,sysflag) VALUES
 (11,'A','方向A',0),(12,'B','方向B',0),(21,'C','旧方向C',0),
 (31,'N1','军士方向一',0),(32,'N2','军士方向二',0),(41,'EMPTY','空方向',0);
INSERT INTO t_csys_scheme_ref_major VALUES (1,11),(1,12),(1,11),(1,NULL),(4,31),(4,32),(5,41),(2,NULL);
INSERT INTO sys_dept VALUES (1,'学院一');
INSERT INTO sys_dict_data VALUES
 ('cur_course_attribute','1','必修'),('cur_course_attribute','1','必修'),
 ('cur_course_attribute','2','限选'),('cur_course_attribute','3','任选'),
 ('sys_subject_module','p1','部队实践'),('cur_program_level','p1','综合项目'),
 ('sys_education_level','1','本科'),('sys_education_level','3','军士');
INSERT INTO t_csys_course
 (id,code,name,college_id,type,course_attr,course_Module,course_Module_Children,major_id,sub_major_id,invocation_sub_major_ids,source_id,location,program_Level,teach_hours,practice_hours,time_Week,unit)
VALUES
 (101,'COMMON','公共课',1,1,'1','69a7f32e2dc370362ef3ee6e','69a7f3992dc370362ef3ee73',NULL,NULL,NULL,NULL,NULL,NULL,16,0,NULL,'2'),
 (102,'A','A专属课',1,1,'1','69a7f33c2dc370362ef3ee70','m1',100,11,NULL,502,NULL,NULL,30,0,NULL,'2'),
 (103,'B','B专属课',1,1,'2','69a7f33c2dc370362ef3ee70','m2',100,12,NULL,503,NULL,NULL,40,0,NULL,'2'),
 (104,'LIST','列表课程',1,3,'2','69a7f3342dc370362ef3ee6f','d1',100,99,' 11, 12 ',504,NULL,NULL,8,0,NULL,'2'),
 (105,'GENERIC','公共调用副本',1,1,'1','69a7f33c2dc370362ef3ee70','m1',100,NULL,NULL,500,NULL,NULL,20,0,NULL,'2'),
 (106,'OVERRIDE','A方向副本',1,1,'1','69a7f33c2dc370362ef3ee70','m1',100,11,NULL,500,NULL,NULL,25,0,NULL,'2'),
 (107,'BLANK','空列表回退指定',1,1,'1','69a7f3342dc370362ef3ee6f','d2',100,12,' ',507,NULL,NULL,7,0,NULL,'2'),
 (108,'EMPTY','空列表公共课',1,1,'3','69a7f32e2dc370362ef3ee6e','u1',NULL,NULL,'',508,NULL,NULL,5,0,NULL,'2'),
 (109,'MINUS','负一子模块',1,1,'1','69a7f3342dc370362ef3ee6f','-1',100,NULL,NULL,509,NULL,NULL,6,0,NULL,'2'),
 (110,'DEL','删除课程',1,1,'1','69a7f33c2dc370362ef3ee70','m1',100,11,NULL,510,NULL,NULL,99,0,NULL,'2'),
 (111,'PRACTICE','按周训练',1,2,'1',NULL,NULL,100,NULL,NULL,511,'p1',NULL,0,0,2,'1'),
 (112,'PROJECT','按时项目',1,4,'2',NULL,NULL,100,NULL,NULL,512,NULL,'p1',0,0,12,'2'),
 (113,'OTHER','其他专业课',1,1,'1','69a7f33c2dc370362ef3ee70','m1',999,NULL,NULL,513,NULL,NULL,99,0,NULL,'2'),
 (114,'MISSING','缺换算记录',1,1,NULL,'69a7f3342dc370362ef3ee6f','unknown',100,11,NULL,514,NULL,NULL,9,0,NULL,'2'),
 (115,'ROOT','源公共课程',1,1,'1','69a7f33c2dc370362ef3ee70','root',100,NULL,NULL,NULL,NULL,NULL,10,0,NULL,'2'),
 (116,'ROOT-A','源课A调用',1,1,'1','69a7f33c2dc370362ef3ee70','root',100,11,NULL,115,NULL,NULL,11,0,NULL,'2'),
 (117,'HISTORY','独立历史副本',1,1,'1','69a7f33c2dc370362ef3ee70','m1',100,11,NULL,502,NULL,NULL,3,0,NULL,'2'),
 (118,'ONLY-A','列表优先课程',1,1,'1','69a7f33c2dc370362ef3ee70','m3',100,12,'11',518,NULL,NULL,4,0,NULL,'2'),
 (201,'LEGACY','旧方向课',1,1,'1','69a7f3342dc370362ef3ee6f','d1',200,21,NULL,601,NULL,NULL,10,0,NULL,'2'),
 (301,'NO-DIR','未设方向课程',1,1,'1','69a7f3342dc370362ef3ee6f',NULL,300,NULL,NULL,701,NULL,NULL,9,0,NULL,'2'),
 (401,'NCO','军士公共模块',1,1,'1','6a50c7bdc55a5223d91a753a','6a50c7eec55a5223d91a753b',400,NULL,NULL,801,NULL,NULL,20,0,NULL,'2'),
 (402,'NCO-A','军士方向一',1,1,'2','6a50c7bdc55a5223d91a753a','6a50c85bc55a5223d91a753d',400,31,NULL,802,NULL,NULL,30,0,NULL,'2'),
 (403,'NCO-B','军士方向二',1,1,'1','6a50c7bdc55a5223d91a753a','6a50c864c55a5223d91a753e',400,32,NULL,803,NULL,NULL,40,0,NULL,'2'),
 (404,'NCO-UNKNOWN','军士未知模块',1,1,'1','6a50c7bdc55a5223d91a753a','nco-unknown',400,NULL,NULL,804,NULL,NULL,5,0,NULL,'2');
UPDATE t_csys_course SET sysflag=2 WHERE id=110;
INSERT INTO fixture_time_credit VALUES
 (101,16,0,1,'学时'),(102,30,0,2,'学时'),(103,40,0,3,'学时'),(104,8,0,0.5,'学时'),
 (105,20,0,1,'学时'),(106,25,0,2,'学时'),(107,7,0,0.5,'学时'),(108,5,0,0.25,'学时'),
 (109,6,0,0.4,'学时'),(110,99,0,9,'学时'),(111,0,2,1,'周'),(112,12,0,0.5,'学时'),
 (113,99,0,9,'学时'),(115,10,0,1,'学时'),(116,11,0,1.1,'学时'),(117,3,0,0.2,'学时'),(118,4,0,0.3,'学时'),
 (201,10,0,1,'学时'),(301,9,0,0.5,'学时'),(401,20,0,1,'学时'),(402,30,0,2,'学时'),(403,40,0,3,'学时'),(404,5,0,0.25,'学时');
INSERT INTO t_csys_training_scheme_ref_course
 SELECT 1,id FROM t_csys_course WHERE id BETWEEN 101 AND 118;
INSERT INTO t_csys_training_scheme_ref_course VALUES (1,101),(2,201),(3,301),(4,401),(4,402),(4,403),(4,404),(6,101);
INSERT INTO t_csys_training_scheme_course_schedule VALUES
 (1,101,1,8,0,0,1),(1,101,1,8,0,0,1),(1,101,2,16,0,0,0),
 (1,101,3,99,0,2,1),(1,101,9,2,0,0,1),(1,111,1,99,0,0,1);
INSERT INTO t_csys_teaching_programme_instance_extract VALUES (1,1,'120',1,0),(2,1,'121',1,0);
INSERT INTO t_csys_teaching_programme_instance_ex_ref_major VALUES (1,11),(2,12);
