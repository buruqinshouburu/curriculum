# Scheme Direction Backend Handoff

Date: 2026-11-24

Repository: `F:/项目/codex/curriculum`, branch `master`.
Backend implementation and targeted verification are complete. No commit or push was made.
Frontend, mock files, and pre-existing dirty logs were not changed by this task.

## Contract

- `majorId` remains the professional category; `subMajorIds` / `subMajorId` remain professions.
- Scheme input adds optional `directionIds`. Directions must be child nodes of selected professions in `t_csys_std_major.parent_id`.
- Scheme detail/list adds `directionNames` and `directionList: [{id, name, parentId}]`, in selection order.
- A direction request sends both `subMajorId` and `directionId`. A direction ID is never substituted for a profession ID.
- On scheme updates, omitted/null `directionIds` preserves the stored selection; `directionIds: []` clears it.
- Omitted/null `subMajorIds` preserves profession references. Partial validation merges stored `majorId`, `subMajorIds`, and `directionIds` before checking their relationship.
- Partial persistence is limited to requests where both `majorId` and `subMajorIds` are null/omitted: null fields are restored from the stored scheme before writing, while non-null fields (including an empty `directionIds` array) win. Full forms carrying profession/category fields retain the existing null-clearing behavior for the other mapper columns.
- The entity update overload validates changes to `majorId` or `subMajorId` against retained directions before writing.
- Course/practice invocation keeps the source applicability unchanged. Same-source specificity is direction > profession > professional category; sibling directions remain independent.
- Training subjects (`type = "2"`) retain the existing scheme-wide rules.
- Removed scheme directions are hidden from ordinary lists, schedules, Word exports, and invocation deduplication; stored course rows are not rewritten or deleted.

Example scheme fields:

```json
{
  "majorId": 50,
  "subMajorIds": [501, 502],
  "directionIds": [5011, 5012],
  "directionNames": ["Direction A1", "Direction A2"],
  "directionList": [
    {"id": 5011, "name": "Direction A1", "parentId": 501},
    {"id": 5012, "name": "Direction A2", "parentId": 501}
  ]
}
```

## API Routes

Routes below are the controller paths; any gateway prefix remains unchanged.
Query/form parameters retain the existing binding style. Only `/course/invoke` and scheme/schedule writes use JSON bodies.

| Route | Direction contract |
| --- | --- |
| `POST /training/scheme`, `PUT /training/scheme` | JSON `directionIds`; legacy `majorId` and `subMajorIds` unchanged |
| `GET /training/scheme/{id}`, `GET /training/scheme/list` | `directionIds`, `directionNames`, `directionList[{id,name,parentId}]` |
| `POST /course/invoke` | Existing invocation body plus `subMajorId` + `directionId` |
| `GET /curriculum/course/scheme/list` | Existing list parameters plus `subMajorId` + `directionId` |
| `GET /curriculum/checkSchemeCourseList` | Existing check parameters plus `subMajorId` + `directionId` |
| `GET /training/scheme/courses/list/{id}` | Optional `subMajorId` + `directionId` |
| `GET /training/scheme/course/schedules/list` | Existing `schemeId` plus optional `subMajorId` + `directionId` |
| `POST /training/scheme/course/schedule`, `POST /training/scheme/course/schedule/list`, `PUT /training/scheme/course/schedule` | Direction context is validated against scheme, profession, course binding, and visibility |
| `POST /training/trainingCourse/export` | `schemeId`, optional `subMajorId` + `directionId` |
| `GET /training/scheme/createWord/{schemeId}` | Optional `subMajorId` + `directionId`; omission exports the full grouped scheme |

Legacy `/curriculum/course/byTemplate` handlers reject a non-null `directionId`; direction invocation must use `/course/invoke`.

## Grouping and Scheduling Boundary

- For each selected profession, selected directions become leaf groups. A profession with no selected directions remains its own group. A1/A2/B is supported.
- Word grouping uses direction IDs, not names. Equal direction names under different professions remain separate groups; headings still show their names.
- Inherited profession/category courses retain the same `courseId` and schedule. Editing or deleting that shared schedule affects all directions inheriting it.
- Direct direction invocations have separate course IDs and therefore independent schedules.
- There is no copy-on-write, per-direction schedule column, or schedule-table migration. Schedule `directionId` is request/filter context and is read from course binding, not separately persisted.
- The touched single-row schedule insert also fixes the existing `teach_hours` column/value mismatch.

## SQL

Run `sql/20261124_add_scheme_directions.sql` against the selected curriculum database before deploying the backend.

- Adds nullable `t_csys_training_scheme.direction_ids VARCHAR(4000)`, using the existing `CourseMajorIdsTypeHandler`.
- Adds nullable `t_csys_course.direction_id BIGINT`.
- Uses `information_schema.columns` checks and prepared DDL for repeat execution.
- No data updates, backfills, deletes, or schedule-table changes.
- Script was inspected but was not executed against a live MySQL database.

## Fresh Verification

Executed on 2026-11-24 using the existing PowerShell test scripts:

```powershell
pwsh -NoProfile -File csys-service/src/test/Run-ScheduleRegression.ps1
# 126 tests found, 126 tests successful, 0 tests failed; exit 0

pwsh -NoProfile -File csys-service/src/test/Run-PracticePermissionRegression.ps1
# 31 tests found, 31 tests successful, 0 tests failed; exit 0

pwsh -NoProfile -File csys-service/src/test/Run-WholeMajorExport.ps1
# 27 tests found, 23 tests successful, 4 tests failed; exit 1

pwsh -NoProfile -File csys-service/target/verify-head-export.ps1
# HEAD source snapshot: 27 found, 23 successful, the same 4 failed; exit 1

git diff --check -- csys-service csys-service-api sql doc
# Exit 0; only repository LF/CRLF conversion warnings
```

The ignored HEAD-check helper and its snapshot/results are under `csys-service/target/`.
It compiles archived HEAD source/test files, explicitly including the original scope utility and course model.

The four identical baseline export failures are in `TrainingWholeMajorExportTest`:

1. `xlsxUsesValueEqualityAndDoesNotExportOverriddenWholeMajor(String): [2] 2`
2. `trainingWordTableLabelsEachExpandedDirection()`
3. `practiceOverridesKeepDistinctTrainingModulesAndProjectLevels(String): [1] 2`
4. `wordExpandsWholeMajorAndUsesExactOverrideForOnlyItsDirection(String): [2] 2`

Their expectations conflict with the existing scheme-wide training-subject behavior. They were not changed, and the export suite is not reported as fully passing.

TDD began with 87 existing passing cases and 14 new failing cases. Review fixes also received regression coverage before implementation.
Current direction coverage includes partial updates, entity parent changes, BeanUtils fields, scheme mapper round trips, hierarchy precedence including legacy null-profession direction rows, revoked selections, source immutability, schedule validation/shared IDs, mixed groups, same-name four/five-year Word tables, actual SQL filtering, and XLSX sibling filtering.

### Review Corrections

`SchemeDirectionSaveExportTest` adds six cases through real service entry points:

- Two Word cases (whole scheme and one direction) start with null `educationLevelName`, cached education label, and nonempty cultivation root/child targets. The actual generated document must contain the complete resolved first paragraph and both targets. Only external/DAO dependencies are mocked.
- Three H2/MyBatis persistence cases clear directions, rename the scheme, or replace directions. They compare stored columns and profession references after the real `selectTrainingSchemeById` and `updateTrainingScheme` mapper calls, then read the saved directions back.
- One real H2/MyBatis complete-form case verifies that explicit null clearing of standard/file/degree fields is not globally disabled.

After correcting test fixture setup, the pre-fix run had 126 tests: 121 passed and five failed (two actual `String.replace` NPEs, three persisted null `major_id` values). Moving the export copy after education-name resolution made the two Word cases pass. The scoped partial-save merge then produced 126/126 passing.

The collaborator-provided `SchemeDirectionGlobalCourseTest` contributes two additional real H2/MyBatis vs Java consistency cases for legacy global courses and exact-direction overrides. It is registered in both the runner compilation sources and selected classes. Its mapper fix and test file were authored by the collaborator; this follow-up only changed the service, separate save/export test, runner registration, and this handoff.

## Changed Files

Paths below are relative to the repository root. New files are marked `(new)`.

### API Beans

Prefix: `csys-service-api/src/main/java/com/doinner/csys/`

- `domain/Course.java`
- `domain/TrainingScheme.java`
- `domain/TrainingSchemeCourseSchedule.java`
- `domain/vo/CourseTemplateVo.java`
- `domain/vo/DirectionVo.java` (new)
- `domain/vo/TrainingCourseVo.java`
- `domain/vo/TrainingSchemeCourseScheduleVo.java`
- `domain/vo/TrainingSchemeCourseVo.java`
- `domain/vo/TrainingSchemeVo.java`

### Backend Java

Prefix: `csys-service/src/main/java/com/doinner/csys/`

- `controller/TrainingController.java`
- `dao/TrainingSchemeMapper.java`
- `service/TrainingService.java`
- `service/CourseMajorSelectionService.java`
- `service/impl/CourseServiceImpl.java`
- `service/impl/CurriculumServiceImpl.java`
- `service/impl/TrainingServiceImpl.java`
- `utils/CourseInvocationScope.java`
- `entity/csys/model/TrainingPlanModel.java`
- `entity/csys/model/TrainingSchemeCourseModel.java`
- `entity/csys/TrainingPlanGenerator.java`
- `entity/csys/FiveYearTrainingPlanGenerator.java`
- `entity/csys/NcoTrainingPlanGenerator.java`

### Mappers

Prefix: `csys-service/src/main/resources/mapper/csys/`

- `CourseMapper.xml`
- `TrainingSchemeMapper.xml`
- `TrainingSchemeCourseScheduleMapper.xml`
- `TrainingSchemeRefCourseMapper.xml`

### Tests and Delivery

- `csys-service/src/test/Run-ScheduleRegression.ps1`
- `csys-service/src/test/java/com/doinner/csys/SchemeDirectionSupportTest.java` (new)
- `csys-service/src/test/java/com/doinner/csys/SchemeDirectionSaveExportTest.java` (new)
- `csys-service/src/test/java/com/doinner/csys/SchemeDirectionGlobalCourseTest.java` (new, collaborator-provided)
- `csys-service/src/test/java/com/doinner/csys/CourseMajorSelectionTest.java`
- `csys-service/src/test/java/com/doinner/csys/SourceCourseScheduleSyncTest.java`
- `csys-service/src/test/java/com/doinner/csys/TrainingScheduleContractTest.java`
- `sql/20261124_add_scheme_directions.sql` (new)
- `doc/20261124-scheme-direction-plan.md` (new)
- `doc/20261124-scheme-direction-handoff.md` (new)

Pre-existing dirty files outside this list, including logs, were left untouched.

## Uncovered Risks

- No live MySQL migration execution, full Spring server integration, production database run, or remote Word upload/download integration was performed.
- Scoped Word generation retains the existing replacement of the scheme `file_id`; scoped files are not separately versioned.
- Four/five-year same-name grouping has document-table assertions. NCO uses the same ID-based grouping change but has no dedicated same-name end-to-end document regression.
- Parent inherited schedules are intentionally shared. This delivery does not claim independent direction-level editing for those schedules.
