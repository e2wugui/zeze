#!/bin/bash
# 由各模块的 test_soak.sh 在 Gradle 根目录加载，端口预检等由各入口自行处理。
summarize_test_xml() {
  python - "$1" <<'EOF'
import sys
from pathlib import Path
import xml.etree.ElementTree as ET

files = list(Path(sys.argv[1]).glob('TEST-*.xml'))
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

run_test_soak() {
  local project=$1 xmlbase="$2/build/test-results" batch="$3/soak-$(date +%Y%m%d-%H%M)"
  local start=${4:-1} end=${5:-10} i task line rc
  local tasks=(allFastTest integrationTest bench)
  local gradle_tasks=("${tasks[@]/#/$project:}")
  mkdir -p "$batch" || return 1
  for i in $(seq "$start" "$end"); do
    echo "=== round $i start $(date '+%Y-%m-%d %H:%M:%S') ===" >> "$batch/master.log"
    # 只清理本模块的上轮 XML，避免依赖失败跳过任务时误读旧结果。
    for task in "${tasks[@]}"; do
      rm -f "$xmlbase/$task"/TEST-*.xml || return 1
    done
    # 即使某项失败也继续后续任务，每轮强制重跑，禁止复用上轮结果。
    ./gradlew "${gradle_tasks[@]}" --continue --rerun-tasks --console=plain ${SOAK_EXTRA_ARGS:-} > "$batch/round$i.log" 2>&1
    rc=$?
    line="round$i:"
    for task in "${tasks[@]}"; do
      line="$line $task=$(summarize_test_xml "$xmlbase/$task")" || return 1
    done
    echo "$line rc=$rc" >> "$batch/master.log"
    echo "=== round $i end $(date '+%Y-%m-%d %H:%M:%S') ===" >> "$batch/master.log"
    # 留出时间释放上一轮测试 JVM 的文件句柄。
    if [ "$i" -lt "$end" ]; then sleep 10; fi
  done
  echo "batch done $(date '+%Y-%m-%d %H:%M:%S')" >> "$batch/master.log"
}
