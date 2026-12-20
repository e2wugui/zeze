#!/bin/bash

cd -- "$(dirname -- "$0")" || exit 1

rm -rf CommitRocks CommitRocks0
rm -rf log
rm -rf manager0
rm -rf manager1
rm -rf manager2
rm -rf master
rm -f dbh2.raft,0.zeze.pal
