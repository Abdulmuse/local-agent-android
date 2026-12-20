#!/usr/bin/env bash
# JVM unit tests for pure-logic classes (no Android SDK needed).
set -euo pipefail
cd "$(dirname "$0")"
OUT="$(mktemp -d)"
javac -encoding UTF-8 -d "$OUT" \
  app/src/main/java/com/abdul/localagent/Safety.java \
  app/src/main/java/com/abdul/localagent/Redactor.java \
  app/src/main/java/com/abdul/localagent/CommandParser.java \
  app/src/main/java/com/abdul/localagent/ModelAdapter.java \
  app/src/main/java/com/abdul/localagent/ModelCatalog.java \
  app/src/main/java/com/abdul/localagent/ConfirmGate.java \
  app/src/main/java/com/abdul/localagent/SpeechLogic.java \
  app/src/main/java/com/abdul/localagent/AgentQuality.java \
  app/src/main/java/com/abdul/localagent/DownloadPolicy.java \
  app/src/main/java/com/abdul/localagent/InstallCatalog.java \
  app/src/main/java/com/abdul/localagent/LocalTools.java \
  app/src/main/java/com/abdul/localagent/WakeLogic.java \
  app/src/main/java/com/abdul/localagent/ModelPresets.java \
  app/src/main/java/com/abdul/localagent/UiLogic.java \
  app/src/main/java/com/abdul/localagent/NotesLogic.java \
  app/src/main/java/com/abdul/localagent/ArabicLogic.java \
  app/src/main/java/com/abdul/localagent/ConversationLogic.java \
  app/src/main/java/com/abdul/localagent/RoutineLogic.java \
  app/src/main/java/com/abdul/localagent/NarrationLogic.java \
  app/src/main/java/com/abdul/localagent/AnnotationLogic.java \
  app/src/main/java/com/abdul/localagent/LatencyLogic.java \
  app/src/main/java/com/abdul/localagent/VisionQaLogic.java \
  app/src/main/java/com/abdul/localagent/SeekLogic.java \
  app/src/main/java/com/abdul/localagent/PaceLogic.java \
  app/src/main/java/com/abdul/localagent/ToolPackLogic.java \
  app/src/main/java/com/abdul/localagent/TaskState.java \
  app/src/main/java/com/abdul/localagent/ModelStateLogic.java \
  app/src/main/java/com/abdul/localagent/HealthLogic.java \
  app/src/main/java/com/abdul/localagent/AppSearchLogic.java \
  app/src/main/java/com/abdul/localagent/WarmLogic.java \
  app/src/main/java/com/abdul/localagent/CustomLogic.java \
  tests/LogicTests.java
java -cp "$OUT" LogicTests
