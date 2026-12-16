# -*- coding: utf-8 -*-
"""结构断言：守住 README 中的关键数字与代码实际一致。

在 CI 中运行；本地亦可执行：
    python test/ci_structure_check.py

断言项（与 README「技术栈」一节的规模描述一一对应）：
    · 控制器数量、@XxxMapping 接口数量
    · frontend/src/views 下的页面组件数量（views 根与 admin/librarian/reader 一级子目录；
      更深层的 .vue 是页面内部拆出的子组件，不计入页面数）
    · docs/04_数据库设计.sql 中 CREATE TABLE 数量
    · test/browser/*.js 不得出现 .waitForTimeout( 调用（固定 sleep；条件等待见 wait_helpers.js）

只做静态统计，不连接数据库、不启动服务，因此可在任意环境重复执行。
"""
import re
import sys
from pathlib import Path

try:
    sys.stdout.reconfigure(encoding='utf-8')
except Exception:
    pass

ROOT = Path(__file__).resolve().parent.parent
CONTROLLER_DIR = ROOT / 'backend' / 'src' / 'main' / 'java' / 'com' / 'library' / 'controller'
VIEWS_DIR = ROOT / 'frontend' / 'src' / 'views'
SQL_FILE = ROOT / 'docs' / '04_数据库设计.sql'
BROWSER_DIR = ROOT / 'test' / 'browser'

ENDPOINT_PATTERN = re.compile(r'@(?:Get|Post|Put|Delete|Patch)Mapping')
TABLE_PATTERN = re.compile(r'CREATE\s+TABLE', re.IGNORECASE)
WAIT_FOR_TIMEOUT_PATTERN = re.compile(r'\.waitForTimeout\s*\(')


def count_controllers():
    return len([p for p in CONTROLLER_DIR.glob('*.java')])


def count_endpoints():
    total = 0
    for p in CONTROLLER_DIR.glob('*.java'):
        total += len(ENDPOINT_PATTERN.findall(p.read_text(encoding='utf-8')))
    return total


def count_views():
    """页面组件 = views/*.vue + views/{admin,librarian,reader}/*.vue。

    views/<角色>/<页面>/ 下的 .vue 是页面拆出的子组件（例如 librarian/borrow/），
    不是路由页面，不计入 README 的“17 个页面组件”口径。
    """
    files = list(VIEWS_DIR.glob('*.vue'))
    for role in ('admin', 'librarian', 'reader'):
        role_dir = VIEWS_DIR / role
        if role_dir.is_dir():
            files.extend(role_dir.glob('*.vue'))
    return len(files)


def count_tables():
    return len(TABLE_PATTERN.findall(SQL_FILE.read_text(encoding='utf-8')))


def find_wait_for_timeout():
    """扫描 test/browser/*.js 顶层脚本（不含 node_modules），返回命中的 '文件:行号' 列表。"""
    hits = []
    for p in sorted(BROWSER_DIR.glob('*.js')):
        text = p.read_text(encoding='utf-8', errors='replace')
        for lineno, line in enumerate(text.splitlines(), 1):
            if WAIT_FOR_TIMEOUT_PATTERN.search(line):
                hits.append('{}:{}'.format(p.relative_to(ROOT).as_posix(), lineno))
    return hits


def main():
    missing = [str(p) for p in (CONTROLLER_DIR, VIEWS_DIR, SQL_FILE, BROWSER_DIR) if not p.exists()]
    if missing:
        print('STRUCTURE_CHECK=FAIL 缺少路径: ' + ', '.join(missing))
        return 1

    wait_hits = find_wait_for_timeout()
    checks = [
        ('controllers', count_controllers(), 15),
        ('endpoints', count_endpoints(), 60),
        ('vue_views', count_views(), 17),
        ('db_tables', count_tables(), 10),
        ('waitForTimeout', len(wait_hits), 0),
    ]

    print('{:<16}{:>8}{:>8}   {}'.format('item', 'actual', 'expect', 'result'))
    print('-' * 46)
    failures = []
    for name, actual, expect in checks:
        ok = actual == expect
        print('{:<16}{:>8}{:>8}   {}'.format(name, actual, expect, 'OK' if ok else 'FAIL'))
        if not ok:
            failures.append('{} (actual={} expect={})'.format(name, actual, expect))

    print()
    if wait_hits:
        print('waitForTimeout 命中（固定 sleep 请改用 test/browser/wait_helpers.js 的条件等待）：')
        for h in wait_hits:
            print('  ' + h)
        print()
    if failures:
        print('STRUCTURE_CHECK=FAIL ' + '; '.join(failures))
        return 1
    print('STRUCTURE_CHECK=PASS')
    return 0


if __name__ == '__main__':
    sys.exit(main())
