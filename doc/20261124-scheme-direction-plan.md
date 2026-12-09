# Scheme Direction Support

Goal: add optional directions below existing scheme professions without renaming either legacy level.

Architecture: retain majorId/subMajorIds; persist directionIds with CourseMajorIdsTypeHandler and invocation directionId separately. Reuse CourseInvocationScope and the shared mapper filter. Training subjects remain scheme-wide.

- [x] Add failing SchemeDirectionSupportTest to Run-ScheduleRegression.ps1 and confirm red (87 existing pass, 14 new fail).
- [x] Extend API beans and scheme persistence; validate selected direction parents before writes and resolve display names.
- [x] Extend invocation copy/deduplication and shared list/schedule SQL; retain source applicability and legacy behavior.
- [x] Extend Word grouping and XLSX direction filtering; verify direction and parent validation.
- [x] Add nullable-column idempotent migration without data updates.
- [x] Run schedule and whole-major regression scripts, inspect diff and report API/test/risk details. Do not commit or push.

Final verification: schedule/direction regression 118/118; practice permission regression 31/31;
whole-major export regression 23/27, with the same four failures reproduced from HEAD sources.
See 20261124-scheme-direction-handoff.md for contracts, the complete file list, and boundaries.
