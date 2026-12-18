from pathlib import Path
import collections
import csv
import re

root = Path(__file__).resolve().parent
with (root.parent / 'action_items.csv').open(encoding='utf-8-sig') as source:
    rows = list(csv.DictReader(source))
assert len(rows) == 1457
owners = {}
for i, x in enumerate(rows, 1):
    module = x['class'].removeprefix('Zeze.').split('.')[0] if x['class'].count('.') >= 2 else x['class'].split('.')[0]
    owner = x['session']
    if owner == '3' and module not in ('Util', 'Component') or module in ('harness','Arch'):
        owner = '0'
    if i in {1449,1450,1454,1455,1456,1457}:
        owner = '3'
    if i in {1448,1452,792,978,996,997,998,999,1000,1031,1032,1033,1057}:
        owner = '0'
    if x['ref'] in {'D9', 'T128', 'T129', 'T145', 'T158', 'T173', 'T162', 'T168', 'T170', 'T186', 'T187', 'T188'} and x['class'].startswith('Zeze.Transaction.'):
        owner = '0'
    assert owners.setdefault(x['path'], owner) == owner
    x['review_status'] = x.pop('status')
    x.update(id=i, module=module, owner=owner, status='PENDING', decision='', reason='', behavior='', risk='', validation='待验证')
for file in sorted(root.glob('[0-3].tsv')):
    with file.open(encoding='utf-8-sig') as source:
        for line in source:
            if not line.strip():
                continue
            i, status, decision, reason, behavior, risk = line.rstrip().split('\t')
            x = rows[int(i)-1]
            assert x['owner'] == file.stem and x['status'] == 'PENDING', (file, i, x)
            assert status in 'IN_PROGRESS MODIFIED RETAINED MERGED DELETED DEFERRED REJECTED'.split()
            assert decision and reason and behavior and risk
            x.update(status=status, decision=decision, reason=reason, behavior=behavior, risk=risk)
with (root / 'additional.tsv').open(encoding='utf-8-sig') as source:
    for extra in csv.DictReader(source, delimiter='\t'):
        x = dict.fromkeys(rows[0], '')
        x.update(extra)
        assert x['id'].startswith('NEW-') and all(r['id'] != x['id'] for r in rows)
        assert all(x[k] for k in ('class','method','decision','reason','risk','behavior'))
        x.update(validation='待验证', report='remediation/additional.tsv', review_status='整改新增', action='新增发现')
        rows.append(x)
# 收集源码中确实存在的接收方法。该映射仅供后续发现及运行，不等于执行成功。
test_src = root.parents[1] / 'ZezeJava/ZezeJavaTest/src'
sources = collections.defaultdict(list)
for path in test_src.rglob('*.java'):
    sources[path.stem].append(path)

def test_methods(s):
    s = re.sub(r"""//[^\n]*|/\*.*?\*/|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'""",'',s,flags=re.S)
    return set(re.findall(r'@(?:org\.junit\.jupiter\.(?:api|params)\.)?(?:Test|ParameterizedTest|RepeatedTest)\b[^;]{0,680}?\bvoid\s+(\w+)\s*\(',s))

methods = {}
entries = {}
def declared(path):
    if path not in methods:
        text = path.read_text(encoding='utf-8-sig') if path.exists() else ''
        entries[path] = test_methods(text)
        methods[path] = set(re.findall(r'\bvoid\s+(\w+)\s*\(', text))
    return methods[path]

overrides = {
    '608': 'TestAllocateIdQuota.quotaShrinksFromProtocolLimit',
    '993': 'TestCollectionDecodeCapacity.testDecodeNegativeSize',
    '892': 'initializeWithoutDaemonUpdatesTimeouts',
    '1012': 'returnedBuffersDoNotRetainRecordsOrEncodingResults',
    '815': 'concurrentUpdatesReachBothTables',
    '940': 'testWeakSetReleasesStoredKey',
    '941': 'testEqualTableKeysShareLock',
    '1046': 'TestJdbcSetInUseRace.conflictingFirstRegistrationMustRecheckGlobal',
    '1047': 'TestJdbcSetInUseRace.conflictingFirstRegistrationMustRecheckGlobal',
}
for x in rows:
    x['targets'] = ''
    if x['status'] in ('PENDING', 'IN_PROGRESS', 'DEFERRED'):
        continue
    path = root.parents[1] / x['path']
    targets = []
    if x['method'] in declared(path):
        targets.append(x['class'] + '.' + x['method'])
    desc = x['behavior'] + ' ' + overrides.get(str(x['id']), '')
    for cls, method in re.findall(r'(?:(\b(?:Test|Bench)\w+)\.)?\b([a-zA-Z_]\w{2,})', desc, flags=re.ASCII):
        for file in sources.get(cls, ()) if cls else (path,):
            if method in declared(file) and method in entries[file]:
                targets.append('.'.join(file.relative_to(test_src).with_suffix('').parts) + '.' + method)
    if str(x['id']) in ('22','380','384','861','862','942'):
        targets.clear()  # 无 Zeze 契约，说明里提到的相邻测试不承担这些 JDK/SDK 示例。
    x['targets'] = '|'.join(dict.fromkeys(targets))
    if not targets and x['status'] != 'DELETED':
        print('需核映射', x['id'], x['class'], x['method'])

with (root / 'tracker.csv').open('w', encoding='utf-8-sig', newline='') as output:
    writer = csv.DictWriter(output, fieldnames=list(rows[0]), lineterminator='\n')
    writer.writeheader()
    writer.writerows(rows)
print(collections.Counter((x['owner'], x['status']) for x in rows[:1457]))

def report(file, title, include):
    lines = ['# ' + title, '', '以下按原始建议和新增发现列出，含承接方。条数不代表移除的方法数。运行验证均未执行。', '']
    for row in rows:
        if include(row):
            lines.append('- {id} {ref} `{class}.{method}` · {status}。{decision}。{reason}。{behavior}。风险为{risk}。'.format_map(row))
    (root / file).write_text('\n'.join(lines).rstrip()+'\n', encoding='utf8')

report('deleted.md','删除与候选去向',lambda x: x['status']=='DELETED' or x['action']=='DELETE' and x['status']!='PENDING')
report('merged.md','合并与承接',lambda x: x['status']=='MERGED' or x['action']=='MERGE' and x['status']!='PENDING')
report('deferred.md','具体阻碍与后续条件',lambda x: x['status']=='DEFERRED')
report('changes.md','逐项改动、漏检机制和风险',lambda x: x['status'] in ('MODIFIED','MERGED','DELETED','REJECTED'))
lines = ['# 静态整改进度', '', '原始快照 270b61182。分类按原方法统计，同一类可能跨阶段。主会话静态核对范围见 review.md，运行验证未执行。', '',
         '|模块|总数|未处理|处理中|修改|保留|合并|删除|暂缓|纠正|','|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|']
for module in sorted({row['module'] for row in rows}) + ['原始建议','新增发现','合计']:
    subset = rows[:1457] if module == '原始建议' else rows[1457:] if module == '新增发现' else rows
    counts = collections.Counter(x['status'] for x in subset if module in ('原始建议','新增发现','合计',x['module']))
    lines.append('|' + module + '|' + str(sum(counts.values())) + '|' + '|'.join(str(counts[k]) for k in 'PENDING IN_PROGRESS MODIFIED RETAINED MERGED DELETED DEFERRED REJECTED'.split()) + '|')
(root / 'progress.md').write_text('\n'.join(lines).rstrip()+'\n',encoding='utf8')
