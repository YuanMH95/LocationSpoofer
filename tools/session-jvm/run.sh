#!/usr/bin/env bash
# Supply a local Kotlin 2.1.10 compiler classpath with stdlib, coroutines, serialization-core,
# org.json, JUnit 4 and compiler dependencies. No Android device or su is used.
set -eu
cd "$(dirname "$0")/../.."
: "${KOTLIN_TEST_CP:?Set KOTLIN_TEST_CP to the JVM test classpath}"
D=core-data/src/main/java/com/vincenthzr/locationspoofer
G=core-geo/src/main/kotlin/com/vincenthzr/locationspoofer
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
java -cp "$KOTLIN_TEST_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
    -classpath "$KOTLIN_TEST_CP" -d "$out" tools/session-jvm/{fakes/*.kt,*IntegrationTest.kt} \
    "$G"/utils/{RoutePath,CoordinateUtils,MotionRealism,GaitTemplate}.kt \
    "$D"/data/repository/{SessionTransitions,LocationRepository,SpoofingServiceController}.kt \
    "$D"/data/state/SpoofingState.kt "$D"/data/model/{RootSolution,RootSetupTestResult,RoutePoint}.kt \
    "$D"/data/motion/{ConfigMotionSink,MotionController}.kt \
    "$D"/utils/{XposedModuleStatus,ConfigManager,FrameworkConfigPublisher,PendingPublication,RecoveryPosition,SystemFileCommands}.kt \
    "$G"/utils/FrameworkConfigChannel.kt
for ((i=0; i<${REPEAT:-1}; i++)); do
    java -cp "$out:$KOTLIN_TEST_CP" org.junit.runner.JUnitCore SessionIntegrationTest
    # ConfigManager and XposedModuleStatus live for the process. Isolate simulated boots.
    for scenario in stopped disabled invalid corrupt legacy legacyEquator legacyMeridian legacyOrigin legacyMalformed asyncService joystick route timeout manualStop start reattach; do
        java -Dscenario="$scenario" -cp "$out:$KOTLIN_TEST_CP" org.junit.runner.JUnitCore RecoveryIntegrationTest
    done
done
