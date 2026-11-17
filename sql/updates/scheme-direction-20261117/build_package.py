"""冻结已通过QA的文本制品，生成英文路径ZIP与SHA256清单。"""
import argparse
import hashlib
import json
from pathlib import Path
import zipfile

ROOT = Path(__file__).resolve().parent
NAME = 'scheme-direction-views-update-20261117'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--qa-report', required=True)
    parser.add_argument('--output-dir', required=True)
    args = parser.parse_args()
    report_bytes = Path(args.qa_report).read_bytes().replace(b'\r\n', b'\n')
    report = json.loads(report_bytes)
    if report['status'] != 'passed' or any(c['status'] != 'passed' for c in report['checks']):
        raise RuntimeError('QA未通过，停止打包')
    for name, expected in report['source_sha256'].items():
        if digest((ROOT / name).read_bytes()) != expected:
            raise RuntimeError('QA后文件变化，需验证受影响范围: ' + name)
    names = ['00-README.md', '02-hours-credits.sql', '03-scheme-import.sql',
             '04-check-and-query.sql', 'deploy.py', 'VALIDATION.md', 'ITERATION.md',
             'reference/02-hours-credits.sql', 'reference/03-scheme-import.sql']
    files = {name: (ROOT / name).read_bytes() for name in names}
    files['QA-report.json'] = report_bytes
    (ROOT / 'QA-report.json').write_bytes(report_bytes)
    for name, data in files.items():
        if not name.isascii() or Path(name).is_absolute() or '..' in Path(name).parts:
            raise RuntimeError('非法包内路径: ' + name)
        data.decode('utf-8')
        if not name.startswith('reference/') and (data.startswith(b'\xef\xbb\xbf') or b'\r' in data):
            raise RuntimeError('新制品须UTF-8无BOM和LF: ' + name)
    hashes = ''.join(digest(files[name]) + '  ' + name + '\n' for name in sorted(files))
    files['SHA256SUMS.txt'] = hashes.encode('utf-8')
    (ROOT / 'SHA256SUMS.txt').write_bytes(files['SHA256SUMS.txt'])
    output = Path(args.output_dir).resolve()
    output.mkdir(parents=True, exist_ok=True)
    final = output / (NAME + '.zip')
    temporary = output / (NAME + '.zip.tmp')
    with zipfile.ZipFile(temporary, 'w', zipfile.ZIP_DEFLATED) as archive:
        for name in sorted(files):
            archive.writestr(NAME + '/' + name, files[name])
    with zipfile.ZipFile(temporary) as archive:
        if archive.testzip():
            raise RuntimeError('ZIP完整性检查失败')
        for name, data in files.items():
            if archive.read(NAME + '/' + name) != data:
                raise RuntimeError('ZIP内容核对失败: ' + name)
    temporary.replace(final)
    checksum = digest(final.read_bytes())
    final.with_suffix('.zip.sha256').write_text(checksum + '  ' + final.name + '\n', encoding='utf-8', newline='\n')
    receipt = {'status': 'passed', 'artifact': str(final), 'bytes': final.stat().st_size,
               'sha256': checksum, 'files': len(files), 'qa_checks': len(report['checks']),
               'verified': ['english_paths','utf8','new_files_lf_no_bom','qa_source_hashes','zip_crc','archived_bytes']}
    final.with_suffix('.package.json').write_text(json.dumps(receipt, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps(receipt, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
