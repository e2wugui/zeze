#!/bin/bash
# 压测浸泡（机器外部负载批次）：allFastTest → integrationTest → bench
# 用法：./test_soak.sh [起始轮] [总轮数]（默认 1 10）；批次结果落仓库根 soak-<日期>-<时分>/
# 批次方法论双保险：--continue（前车道红不掐死后车道）+ --rerun-tasks（Test 任务增量 UP-TO-DATE 假绿，test20-20261014 实锤）
# 来源于 test5-20261015.tmp 收编（2026-10-16）：轮数/批次目录参数化，XML 汇总路径去机器硬编码。
set -u
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT/ZezeJava" || exit 1
BATCH="$ROOT/soak-$(date +%Y%m%d-%H%M)"
mkdir -p "$BATCH"
XMLBASE="$ROOT/ZezeJava/ZezeJavaTest/build/test-results"

TASKS=(allFastTest integrationTest bench)
GRADLE_TASKS=("${TASKS[@]/#/:ZezeJavaTest:}")

summarize() { # 无 XML 表示本轮未生成测试报告。
  TASK_DIR="$1" XMLBASE="$XMLBASE" python - <<'EOF'
import os
from pathlib import Path
import xml.etree.ElementTree as ET

files = list((Path(os.environ['XMLBASE']) / os.environ['TASK_DIR']).glob('TEST-*.xml'))
if not files:
    print("SKIPPED")
else:
    suites = [ET.parse(file).getroot() for file in files]
    tests, failures, errors, skipped = (
        sum(int(suite.get(key, '0')) for suite in suites)
        for key in ('tests', 'failures', 'errors', 'skipped')
    )
    print(f"{tests}/{failures}f/{errors}e/{skipped}s")
EOF
}

START=${1:-1}
ROUNDS=${2:-10}

# 预检：固定测试端口段 318xx 被占 = 上批孤儿测试 JVM（死批 daemon 挂死后 worker 无人收尸，
# 抓着监听端口+.pal/.raft 句柄，导致全批确定性 bind/delete 红——soak-20261018-1737 批 20×12f 实锤）。
# 只杀持有端口的 java 进程（taskkill /T 连同其子进程），清不干净则中止。
zombie_ports=$(netstat -ano | grep -E 'TCP +127\.0\.0\.1:318[0-9][0-9] .*LISTENING' || true)
if [ -n "$zombie_ports" ]; then
  echo "WARN: 318xx 端口段被占用，疑似上批孤儿测试 JVM："
  echo "$zombie_ports"
  for pid in $(echo "$zombie_ports" | awk '{print $NF}' | sort -u); do
    if tasklist //FI "PID eq $pid" 2>/dev/null | grep -qi 'java.exe'; then
      echo "WARN: 杀孤儿 java PID $pid（注意：若其父构建仍挂死，会因 --continue 复活续跑，须连脚本/launcher/daemon 一并清理）"
      taskkill //T //F //PID "$pid" 2>/dev/null || true
    else
      echo "ABORT: 端口被非 java 进程占用 PID $pid，不敢自动清理" >&2
      exit 1
    fi
  done
  sleep 2
  if netstat -ano | grep -qE 'TCP +127\.0\.0\.1:318[0-9][0-9] .*LISTENING'; then
    echo "ABORT: 清理后 318xx 仍被占用，退出" >&2
    exit 1
  fi
fi
for i in $(seq "$START" "$ROUNDS"); do
  echo "=== round $i start $(date '+%Y-%m-%d %H:%M:%S') ===" >> "$BATCH/master.log"
  # 轮前清各车道XML结果目录：gradle跳过的车道（依赖失败）不会留旧XML，杜绝上轮结果被陈旧回读
  # 当成本轮（soak-20261110-1938批7轮"216/3f"实为第1轮XML回声的实锤）。
  for task in "${TASKS[@]}"; do
    rm -rf "$XMLBASE/$task" || exit 1
  done
  # SOAK_EXTRA_ARGS：附加 Gradle 参数透传（如 -PzezeTestDatabase=MySql）
  ./gradlew "${GRADLE_TASKS[@]}" --continue --rerun-tasks --console=plain ${SOAK_EXTRA_ARGS:-} > "$BATCH/round$i.log" 2>&1
  rc=$?
  line="round$i:"
  for task in "${TASKS[@]}"; do
    line="$line $task=$(summarize "$task")"
  done
  line="$line rc=$rc"
  echo "$line" >> "$BATCH/master.log"
  echo "=== round $i end $(date '+%Y-%m-%d %H:%M:%S') ===" >> "$BATCH/master.log"
  # 轮间歇：上轮末尾JVM句柄/临时文件释放余量（Windows），8min轮次下零成本。
  [ "$i" -lt "$ROUNDS" ] && sleep 10
done
echo "batch done $(date '+%Y-%m-%d %H:%M:%S')" >> "$BATCH/master.log"
