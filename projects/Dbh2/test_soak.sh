#!/bin/bash
# bash test_soak.sh [起始轮] [结束轮]，日志写入本模块的 soak-<日期>-<时分>/。
set -u
DBH2=$(cd -- "$(dirname -- "$0")" && pwd) || exit 1
cd "$DBH2/../../ZezeJava" || exit 1
source ./gradle/test-soak.sh || exit 1
run_test_soak :Dbh2 "$DBH2" "$DBH2" "$@"
