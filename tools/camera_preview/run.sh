#!/bin/sh
# usage: run.sh <classes dir with compiled app> <classpath: android.jar:kotlin-stdlib.jar> <outdir>
set -e
D=$(dirname "$0"); mkdir -p "$3"
kotlinc -J-Xmx3g "$D/Pose.kt" -cp "$1:$2" -d "$3/pose"
java -cp "$3/pose:$1:$2" preview.PoseKt > "$3/poses.txt"
python3 "$D/render.py" "$3/poses.txt" "$3"
