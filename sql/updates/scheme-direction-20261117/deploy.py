#!/usr/bin/env python3
"""用已有 mysql 客户端备份、更新或回退两个视图。Python 3.10+，仅标准库。"""
import argparse
import datetime as dt
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
VIEWS = ('v_csys_training_scheme_import', 'v_csys_scheme_hours_credits')


def now():
    return dt.datetime.now(dt.timezone.utc).isoformat()


def mysql(args, sql):
    cmd = [args.mysql, '--defaults-extra-file=' + str(Path(args.defaults_file).resolve()),
           '--default-character-set=utf8mb4', '--batch', '--skip-column-names',
           '--database=' + args.database]
    result = subprocess.run(cmd, input=('SET SESSION group_concat_max_len=65535;\n'+sql).encode('utf-8'), capture_output=True)
    if result.returncode:
        raise RuntimeError(result.stderr.decode('utf-8', errors='replace').strip())
    return result.stdout.decode('utf-8')


def unescape(text):
    values = {'0': '\0', 'n': '\n', 'r': '\r', 't': '\t', '\\': '\\'}
    return re.sub(r'\\([0nrt\\])', lambda m: values[m[1]], text)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def restorable_definition(definition):
    # MySQL 8 SHOW CREATE can emit invalid AS `` for unnamed UNION literals
    # inside a CTE. Remove only empty aliases outside quoted strings/identifiers.
    token = re.compile(r"'(?:''|\\.|[^'\\])*'|`(?:``|[^`])*`|\bAS\s+``", re.I)
    definition = token.sub(lambda m: m[0] if m[0][0] in "'`" else '', definition)
    return re.sub(r'^CREATE\s+', 'CREATE OR REPLACE ', definition, count=1, flags=re.I)


def check(args):
    # NULL-safe keys support schemes with no assigned direction.
    statements = [
        "SELECT COUNT(*) FROM (SELECT `培养方案ID`,`专业方向ID`,`课程ID` FROM v_csys_training_scheme_import "
        "GROUP BY `培养方案ID`,`专业方向ID`,`课程ID` HAVING COUNT(*)>1) x;",
        "SELECT COUNT(*) FROM (SELECT `培养方案ID`,`专业方向ID`,`行类型`,`体系`,`模块类别`,`父模块ID`,`模块ID` "
        "FROM v_csys_scheme_hours_credits GROUP BY `培养方案ID`,`专业方向ID`,`行类型`,`体系`,`模块类别`,`父模块ID`,`模块ID` "
        "HAVING COUNT(*)>1) x;",
        "SELECT COUNT(*) FROM v_csys_scheme_hours_credits h LEFT JOIN "
        "(SELECT `培养方案ID` sid,`专业方向ID` did,COUNT(*) n,ROUND(SUM(COALESCE(`实际学时`,0)),2) h,"
        "ROUND(SUM(COALESCE(`学分`,0)),2) c,ROUND(SUM(COALESCE(`周数`,0)),2) w "
        "FROM v_csys_training_scheme_import GROUP BY `培养方案ID`,`专业方向ID`) x "
        "ON x.sid=h.`培养方案ID` AND x.did <=> h.`专业方向ID` WHERE h.`行类型`='合计' "
        "AND (h.`课程数量`<>COALESCE(x.n,0) OR h.`小计学时`<>COALESCE(x.h,0) "
        "OR h.`小计学分`<>COALESCE(x.c,0) OR h.`小计周数`<>COALESCE(x.w,0));",
        "SELECT COUNT(*) FROM (SELECT DISTINCT `培养方案ID`,`专业方向ID` FROM v_csys_training_scheme_import) c "
        "LEFT JOIN v_csys_scheme_hours_credits h ON h.`培养方案ID`=c.`培养方案ID` "
        "AND h.`专业方向ID` <=> c.`专业方向ID` AND h.`行类型`='合计' WHERE h.`培养方案ID` IS NULL;"
    ]
    counts = []
    for i, statement in enumerate(statements, 1):
        try:
            counts.append(int(mysql(args, statement).strip()))
        except Exception as error:
            raise RuntimeError('检查 ' + str(i) + ' 失败: ' + str(error)) from error
    if any(counts):
        raise RuntimeError('唯一键/方向对账检查失败: ' + str(counts))
    return counts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['check', 'apply', 'rollback'])
    parser.add_argument('--mysql', default='mysql', help='已有 mysql 客户端路径')
    parser.add_argument('--defaults-file', required=True, help='已配置的 MySQL 客户端配置文件；请限制其读取权限')
    parser.add_argument('--database', required=True, help='目标业务数据库名；没有默认值')
    parser.add_argument('--backup-dir', help='apply 的新建备份目录，或 rollback 的既有备份目录')
    args = parser.parse_args()
    state = {'started_at': now(), 'action': args.action, 'database': args.database,
             'status': 'running', 'stage': 'preflight', 'stages': []}
    folder = None
    receipt_name = ('receipt.json' if args.action == 'apply'
                    else args.action + '-' + dt.datetime.now().strftime('%Y%m%d-%H%M%S-%f') + '.json')

    def receipt(stage):
        state['stage'] = stage
        state['stages'].append({'stage': stage, 'at': now()})
        if folder:
            tmp = folder / (receipt_name + '.tmp')
            tmp.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding='utf-8')
            tmp.replace(folder / receipt_name)

    try:
        env = mysql(args, 'SELECT VERSION(), DATABASE();').strip().split('\t')
        if len(env) != 2 or env[1] != args.database or not re.match(r'^8\.', env[0]):
            raise RuntimeError('本包验证范围为 MySQL 8.x；数据库必须明确匹配: ' + repr(env))
        state['mysql_version'] = env[0]
        if args.action == 'check':
            state['checks'] = check(args)
        elif args.action == 'rollback':
            if not args.backup_dir:
                raise RuntimeError('rollback 必须指定 --backup-dir')
            folder = Path(args.backup_dir).resolve()
            meta = json.loads((folder / 'backup.json').read_text(encoding='utf-8'))
            if meta['database'] != args.database or sha(folder / 'restore.sql') != meta['sha256']:
                raise RuntimeError('备份数据库或 SHA256 不匹配')
            mysql(args, (folder / 'restore.sql').read_text(encoding='utf-8'))
            receipt('rolled_back')
        else:
            # Cheap dependency checks before DDL; do not create or replace the helper.
            mysql(args, 'SELECT course_id,hours,weeks,credits,unit_name FROM v_csys_course_time_credit LIMIT 0;'
                        'SELECT invocation_sub_major_ids,source_id FROM t_csys_course LIMIT 0;')
            duplicates = mysql(args, 'SELECT COUNT(*) FROM (SELECT course_id FROM v_csys_course_time_credit '
                                     'GROUP BY course_id HAVING COUNT(*)>1) x;').strip()
            if duplicates != '0':
                raise RuntimeError('v_csys_course_time_credit 课程ID不唯一，停止更新')
            new_folder = Path(args.backup_dir or ROOT / 'backups' / dt.datetime.now().strftime('%Y%m%d-%H%M%S-%f')).resolve()
            new_folder.mkdir(parents=True, exist_ok=False)
            folder = new_folder  # Never overwrite a previous backup.
            receipt('backing_up')
            definitions = ['SET NAMES utf8mb4;']
            raw_definitions = {}
            for view in VIEWS:
                exists = mysql(args, "SELECT COUNT(*) FROM information_schema.VIEWS WHERE TABLE_SCHEMA=DATABASE() "
                               "AND TABLE_NAME='" + view + "';").strip()
                if exists == '1':
                    fields = mysql(args, 'SHOW CREATE VIEW `' + view + '`;').rstrip('\r\n').split('\t')
                    if len(fields) < 4 or not all(re.fullmatch(r'[A-Za-z0-9_]+', f) for f in fields[2:4]):
                        raise RuntimeError('无法读取原视图字符集信息: ' + view)
                    definitions.append('SET NAMES ' + fields[2] + ' COLLATE ' + fields[3] + ';')
                    raw_definitions[view] = {'sql': unescape(fields[1]), 'charset': fields[2], 'collation': fields[3]}
                    definition = restorable_definition(unescape(fields[1]))
                    definitions.append(definition.rstrip(';') + ';')
                else:
                    # Never replace a business table of the same name.
                    tables = mysql(args, "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() "
                                   "AND TABLE_NAME='" + view + "';").strip()
                    if tables != '0':
                        raise RuntimeError(view + ' 已存在且不是视图，停止更新')
                    definitions.append('DROP VIEW IF EXISTS `' + view + '`;')
            restore = folder / 'restore.sql'
            restore.write_text('\n\n'.join(definitions) + '\n', encoding='utf-8', newline='\n')
            (folder / 'original-definitions.json').write_text(json.dumps(raw_definitions, ensure_ascii=False, indent=2), encoding='utf-8')
            meta = {'database': args.database, 'created_at': now(), 'sha256': sha(restore)}
            (folder / 'backup.json').write_text(json.dumps(meta, indent=2), encoding='utf-8')
            receipt('backed_up')
            state['sql_sha256'] = {name: sha(ROOT / name) for name in ['03-scheme-import.sql','02-hours-credits.sql']}
            try:
                for name in ['03-scheme-import.sql', '02-hours-credits.sql']:
                    receipt('applying_' + name)
                    mysql(args, (ROOT / name).read_text(encoding='utf-8'))
                state['checks'] = check(args)
                receipt('verified')
            except Exception:
                # MySQL DDL is not transactional; explicitly restore both definitions on failure.
                try:
                    mysql(args, restore.read_text(encoding='utf-8'))
                    state['automatic_rollback'] = 'passed'
                except Exception as rollback_error:
                    state['automatic_rollback'] = 'failed'
                    state['rollback_error'] = str(rollback_error)
                raise
        state['status'] = 'passed'
        state['exit_code'] = 0
    except Exception as error:
        state['status'] = 'failed'
        state['error'] = str(error)
        state['exit_code'] = 1
    state['ended_at'] = now()
    receipt(state['status'])
    print(json.dumps(state, ensure_ascii=False, indent=2))
    return state['exit_code']


if __name__ == '__main__':
    sys.exit(main())
