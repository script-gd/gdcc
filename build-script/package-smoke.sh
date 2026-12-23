#!/usr/bin/env bash
set -euo pipefail

# Run from the downloaded artifact directory with the plugin's JRE, not the runner JDK.
java_bin="${1:?expected path to gdcc-jre java}"
addon="${2:?expected packaged addon zip}"
unzip -qo gdcc-*-libs.zip
for mode in debug release; do
    game="game-$mode"
    mkdir "$game"
    cat > "$game/project.godot" <<'GODOT'
config_version=5
[application]
config/name="PackageSmoke"
GODOT
    cat > "$game/probe.gd3" <<'GD'
class_name PackageProbe
extends RefCounted

func answer() -> int:
    return 42
GD
    cat > "$game/driver.gd" <<'GD'
extends SceneTree

func _initialize() -> void:
    if ClassDB.class_exists("PackageProbe") and ClassDB.instantiate("PackageProbe").call("answer") == 42:
        print("GDCC_PACKAGE_PASS")
        quit()
    else:
        quit(1)
GD
    "$java_bin" --enable-native-access=ALL-UNNAMED -jar gdcc-*.jar --opt "$mode" "$game/project.godot"
    "$GODOT_BIN" --headless --editor --path "$game" --quit-after 600 | tee "$game/editor.log"
    grep -Fq 'res://bin/gdcc.gdextension' "$game/.godot/extension_list.cfg"
    grep -Fq 'Loading PackageSmoke_' "$game/editor.log"
    "$GODOT_BIN" --headless --path "$game" -s res://driver.gd | tee "$game/runtime.log"
    grep -Fq 'GDCC_PACKAGE_PASS' "$game/runtime.log"
done

# Compiling a game does not load the shipped editor library. Probe it separately so a
# missing or wrong-architecture plugin cannot be masked by the newly built game extension.
unzip -q "$addon" -d editor
mkdir -p editor/addons/probe
cat > editor/project.godot <<'GODOT'
config_version=5
[application]
config/name="AddonSmoke"
[editor_plugins]
enabled=PackedStringArray("res://addons/probe/plugin.cfg")
GODOT
cat > editor/addons/probe/plugin.cfg <<'CFG'
[plugin]
name="AddonSmoke"
description="Check packaged extension registration"
author="GDCC"
version="1"
script="probe.gd"
CFG
cat > editor/addons/probe/probe.gd <<'GD'
@tool
extends EditorPlugin

func _enter_tree() -> void:
    if ClassDB.can_instantiate("GdccRpcClient"):
        print("GDCC_ADDON_PASS")
GD
"$GODOT_BIN" --headless --editor --path editor --quit-after 600 | tee editor/editor.log
grep -Fq 'GDCC_ADDON_PASS' editor/editor.log
