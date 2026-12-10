#!/bin/sh
set -eu
clipnest_root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
exec java -classpath "$clipnest_root/gradle/wrapper/gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain "$@"
