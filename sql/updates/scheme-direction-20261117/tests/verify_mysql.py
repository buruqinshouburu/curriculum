"""在独立临时 MySQL 8.x 实例运行集成回归；不连接现有业务实例。"""
import argparse
from decimal import Decimal
import importlib.util
import hashlib
import json
import os
import shutil
from pathlib import Path
import subprocess
import sys
import time

import pymysql

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--mysql-bin', required=True)
    parser.add_argument('--work-dir', required=True)
    parser.add_argument('--port', type=int, default=33317)
    args = parser.parse_args()
    work = Path(args.work_dir).resolve()
    work.mkdir(parents=True, exist_ok=True)
    data = work / 'data'
    binary = Path(args.mysql_bin).resolve()
    log = work / 'mysql.log'
    started = time.time()
    result = None
    if not data.exists():
        result = subprocess.run([str(binary / 'mysqld.exe'), '--no-defaults', '--initialize-insecure',
                             '--basedir=' + str(binary.parent), '--datadir=' + str(data),
                             '--log-error=' + str(log)], capture_output=True)
    if result is not None and result.returncode:
        raise RuntimeError(result.stderr.decode(errors='replace') + '\n' + log.read_text(errors='replace'))
    proc = subprocess.Popen([str(binary / 'mysqld.exe'), '--no-defaults', '--basedir=' + str(binary.parent),
                             '--datadir=' + str(data), '--port=' + str(args.port), '--bind-address=127.0.0.1',
                             '--mysqlx=OFF', '--skip-log-bin', '--log-error=' + str(log)],
                            creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    checks = []
    conn = None
    report = {'status': 'running', 'scope': 'isolated MySQL fixture; external helper contract stub',
              'started_at_epoch': started, 'checks': checks}

    report['source_sha256'] = {str(f.relative_to(ROOT)).replace('\\','/'): hashlib.sha256(f.read_bytes()).hexdigest()
        for f in [ROOT/'03-scheme-import.sql',ROOT/'02-hours-credits.sql',ROOT/'04-check-and-query.sql',ROOT/'deploy.py',ROOT/'tests/fixture.sql',Path(__file__).resolve()]}

    def save():
        (work / 'report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')

    def test(name, fn):
        try:
            fn()
            checks.append({'name': name, 'status': 'passed'})
        except Exception as error:
            checks.append({'name': name, 'status': 'failed', 'error': str(error)})
            raise
        finally:
            save()

    def eq(a, b):
        assert a == b, repr((a, b))

    def rows(sql):
        with conn.cursor() as cur:
            cur.execute(sql)
            return cur.fetchall()

    def scalar(sql):
        return rows(sql)[0][0]

    try:
        for _ in range(100):
            if proc.poll() is not None:
                raise RuntimeError(log.read_text(errors='replace'))
            try:
                conn = pymysql.connect(host='127.0.0.1', port=args.port, user='root', charset='utf8mb4', autocommit=True)
                break
            except pymysql.OperationalError:
                time.sleep(0.2)
        if conn is None:
            raise RuntimeError('临时 MySQL 启动超时')
        report['mysql_version'] = scalar('SELECT VERSION()')
        db_name = 'fixture_' + str(int(time.time()))
        rows('CREATE DATABASE ' + db_name + ' CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci')
        rows('USE ' + db_name)
        cfg = work / 'client.cnf'
        cfg.write_text('[client]\nuser=root\nhost=127.0.0.1\nport=' + str(args.port) + '\nprotocol=tcp\n', encoding='utf-8')
        spec = importlib.util.spec_from_file_location('deployment', ROOT / 'deploy.py')
        deploy = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(deploy)
        from argparse import Namespace
        client = Namespace(mysql=str(binary / 'mysql.exe'), defaults_file=str(cfg), database=db_name)

        def execute(path):
            sql = path.read_text(encoding='utf-8-sig')
            if path.parent.name == 'reference':
                sql = sql.replace('SET NAMES utf8mb4;', 'SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;')
                for alias in ['s','d']:
                    sql = sql.replace('CAST('+alias+'.direction_id AS CHAR)', 'CAST('+alias+'.direction_id AS CHAR) COLLATE utf8mb4_unicode_ci')
                for alias in ['c','x']:
                    expression = "REPLACE("+alias+".invocation_sub_major_ids, ' ', '')"
                    sql = sql.replace(expression, expression+' COLLATE utf8mb4_unicode_ci')
            return deploy.mysql(client, sql)

        run_dir = work / ('run-' + str(int(time.time())))
        run_dir.mkdir()
        test('fixture tables and helper contract', lambda: execute(ROOT / 'tests/fixture.sql'))
        test('baseline attachment views compile with collation-only compatibility repair', lambda: [execute(ROOT / 'reference/03-scheme-import.sql'), execute(ROOT / 'reference/02-hours-credits.sql')])
        originals = {v: rows('SHOW CREATE VIEW ' + v)[0][1] for v in deploy.VIEWS}
        original_columns = {v: [r[0] for r in rows('SHOW COLUMNS FROM '+v)] for v in deploy.VIEWS}

        def cli(action, backup, expected=0, script=ROOT/'deploy.py'):
            p = subprocess.run([sys.executable, str(script), action, '--mysql', client.mysql,
                                '--defaults-file', str(cfg), '--database', db_name, '--backup-dir', str(backup)],
                               capture_output=True, env={**os.environ, 'PYTHONIOENCODING':'utf-8'})
            output = p.stdout.decode('utf-8',errors='replace')
            # Console default encoding may differ on Windows; force UTF-8 for the child below.
            (work / (backup.name + '-' + action + '.log')).write_bytes(p.stdout + p.stderr)
            eq(p.returncode, expected)
            return output

        test('apply backs up both definitions and passes reconciliation', lambda: cli('apply', run_dir/'backup-1'))
        test('original column names and order remain a prefix', lambda: [eq(
            [r[0] for r in rows('SHOW COLUMNS FROM '+v)][:len(original_columns[v])], original_columns[v]) for v in deploy.VIEWS])
        test('read-only delivered query script executes', lambda: execute(ROOT/'04-check-and-query.sql'))
        expected_a = {101,102,104,106,108,109,111,112,114,116,117,118}
        expected_b = {101,103,104,105,107,108,109,111,112,115}
        test('direction A exact membership including override and historical copy', lambda: eq(
            {r[0] for r in rows('SELECT `课程ID` FROM v_csys_training_scheme_import WHERE `培养方案ID`=1 AND `专业方向ID`=11')}, expected_a))
        test('direction B exact membership including common fallback and blank list', lambda: eq(
            {r[0] for r in rows('SELECT `课程ID` FROM v_csys_training_scheme_import WHERE `培养方案ID`=1 AND `专业方向ID`=12')}, expected_b))
        test('duplicate relations and dictionaries do not multiply rows', lambda: eq(scalar(
            'SELECT COUNT(*) FROM v_csys_training_scheme_import WHERE `培养方案ID`=1'),22))
        test('direction A independent hours credits and weeks', lambda: eq(rows(
            "SELECT `小计学时`,`小计学分`,`小计周数`,`课程数量` FROM v_csys_scheme_hours_credits WHERE `培养方案ID`=1 AND `专业方向ID`=11 AND `行类型`='合计'")[0],
            (Decimal('120'),Decimal('9.25'),Decimal('2'),12)))
        test('direction B independent hours credits and weeks', lambda: eq(rows(
            "SELECT `小计学时`,`小计学分`,`小计周数`,`课程数量` FROM v_csys_scheme_hours_credits WHERE `培养方案ID`=1 AND `专业方向ID`=12 AND `行类型`='合计'")[0],
            (Decimal('124'),Decimal('9.15'),Decimal('2'),10)))
        test('missing helper retained with visible counters', lambda: eq(rows(
            "SELECT `学时缺失课程数`,`学分缺失课程数`,`属性待核课程数`,`学时比例` FROM v_csys_scheme_hours_credits WHERE `培养方案ID`=1 AND `专业方向ID`=11 AND `行类型`='合计'")[0], (1,1,1,None)))
        test('discipline child modules no longer collapsed and -1 falls back', lambda: eq(
            {r[0] for r in rows("SELECT `模块ID` FROM v_csys_scheme_hours_credits WHERE `培养方案ID`=1 AND `专业方向ID`=12 AND `父模块ID`='69a7f3342dc370362ef3ee6f' AND `行类型`='明细'")},
            {'d1','d2','69a7f3342dc370362ef3ee6f'}))
        test('practice and project with same code remain distinct modules', lambda: eq(scalar(
            "SELECT COUNT(*) FROM v_csys_scheme_hours_credits WHERE `培养方案ID`=1 AND `专业方向ID`=12 AND `模块ID`='p1' AND `行类型`='明细'"),2))
        test('legacy direction fallback ignores null relation', lambda: eq(rows(
            'SELECT `专业方向ID`,`课程ID` FROM v_csys_training_scheme_import WHERE `培养方案ID`=2'), ((21,201),)))
        test('no direction is an explicit null bucket', lambda: eq(rows(
            'SELECT `专业方向ID`,`课程ID` FROM v_csys_training_scheme_import WHERE `培养方案ID`=3'), ((None,301),)))
        test('empty direction retains zero total', lambda: eq(rows(
            "SELECT `课程数量`,`小计学时`,`小计学分` FROM v_csys_scheme_hours_credits WHERE `培养方案ID`=5 AND `行类型`='合计'")[0],(0,0,0)))
        test('NCO unknown module included and actual credits exposed', lambda: eq(rows(
            "SELECT `专业方向ID`,`小计学时`,`小计学分` FROM v_csys_scheme_hours_credits WHERE `培养方案ID`=4 AND `行类型`='合计' ORDER BY `专业方向ID`"),
            ((31,Decimal('55'),Decimal('3.25')),(32,Decimal('65'),Decimal('4.25')))))
        test('schedule only active checked rows and no week conversion', lambda: eq(rows(
            'SELECT `学期学时1`,`成绩录入学期（最后一个学期）` FROM v_csys_training_scheme_import WHERE `培养方案ID`=1 AND `专业方向ID`=11 AND `课程ID`=101')[0], (Decimal('16'),9)))
        test('direction specific credit requirement', lambda: eq(rows(
            'SELECT DISTINCT `专业方向ID`,`专业总学分要求` FROM v_csys_training_scheme_import WHERE `培养方案ID`=1 ORDER BY `专业方向ID`'), ((11,'120'),(12,'121'))))
        test('reapply is idempotent with independent backup', lambda: cli('apply', run_dir/'backup-2'))
        previous_receipt = (run_dir/'backup-1/receipt.json').read_bytes()
        test('existing backup directory is rejected', lambda: cli('apply', run_dir/'backup-1',1))
        test('rejected apply preserves existing receipt', lambda: eq((run_dir/'backup-1/receipt.json').read_bytes(), previous_receipt))
        test('rollback restores original view definitions', lambda: cli('rollback', run_dir/'backup-1'))
        test('restored definitions match byte for byte', lambda: eq(
            {v: rows('SHOW CREATE VIEW ' + v)[0][1] for v in deploy.VIEWS}, originals))
        # A missing dependency makes DDL fail after backup; verify automatic restoration.
        rows('ALTER TABLE t_csys_course RENAME COLUMN invocation_sub_major_ids TO hidden_invocation')
        test('missing column preflight rejects without DDL', lambda: cli('apply', run_dir/'rejected',1))
        rows('ALTER TABLE t_csys_course RENAME COLUMN hidden_invocation TO invocation_sub_major_ids')
        # Inject a failure after the second DDL in an isolated copy of the package.
        candidate = run_dir/'candidate'
        candidate.mkdir()
        for name in ['deploy.py','03-scheme-import.sql','02-hours-credits.sql']:
            shutil.copy2(ROOT/name,candidate/name)
        with (candidate/'02-hours-credits.sql').open('a',encoding='utf-8') as f:
            f.write('\nSELECT * FROM deliberately_missing_table;\n')
        test('DDL failure triggers automatic rollback', lambda: cli('apply', run_dir/'backup-failure',1,candidate/'deploy.py'))
        receipt = json.loads((run_dir/'backup-failure/receipt.json').read_text(encoding='utf-8'))
        test('failed DDL records automatic rollback success', lambda: eq(receipt.get('automatic_rollback'),'passed'))
        test('automatic rollback restores both definitions', lambda: eq(
            {v: rows('SHOW CREATE VIEW ' + v)[0][1] for v in deploy.VIEWS}, originals))
        test('final apply after recovery', lambda: cli('apply', run_dir/'backup-final'))
        report['status'] = 'passed'
    except Exception as error:
        report['status'] = 'failed'
        report['error'] = str(error)
        raise
    finally:
        report['ended_at_epoch'] = time.time()
        report['elapsed_seconds'] = report['ended_at_epoch'] - started
        save()
        if conn:
            try:
                rows('SHUTDOWN')
            except Exception:
                pass
            conn.close()
        try:
            proc.wait(timeout=15)
        except subprocess.TimeoutExpired:
            proc.terminate()
            proc.wait(timeout=10)
        print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
