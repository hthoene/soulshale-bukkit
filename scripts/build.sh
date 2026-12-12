#!/usr/bin/env bash
# Builds the layer. Output in build/dist/plugins/: bukkit/ (the Soulshale plugin package:
# plugin.toml, the library (libopenbukkit_jvm.so/.dylib, openbukkit_jvm.dll), openbukkit-jvm.jar, openbukkit.jar, nms.jar) and the example
# plugins HelloBukkit.jar and VBench.jar. Copy the contents into a server's plugins/ directory.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"

# The steps run in parallel as far as they need each other (scripts/env.sh: step).
LOGS="$BUILD/logs/build"
fetch_libraries
fetch_minecraft

build_bukkit() {
    compile_java "$BUILD/classes/bukkit" "$BUILD/classes/jvm:$BUILD/classes/nms:$CLASSPATH_LIBS:$CLASSPATH_MC" bukkit/src
    "$JAVA" scripts/StripBridges.java "$BUILD/classes/bukkit"
    cp -r bukkit/resources/. "$BUILD/classes/bukkit/"
    # The layer version for the server version string (VBuildInfo).
    sed -n 's/^version = "\(.*\)"/\1/p' package/plugin.toml > "$BUILD/classes/bukkit/org/openbukkit/layer-version"
    # The Minecraft version NMS mode is built for (NmsMode: off on a server of another version).
    grep -v '^#' nms/minecraft.txt | cut -d' ' -f1 > "$BUILD/classes/bukkit/org/openbukkit/nms-minecraft"
}
# build_compat <name> <compile class path> <bundled jars>
build_compat() {
    local name="$1" compat="compat/$1" bundle
    compile_java "$BUILD/classes/compat/$name" "$2" "$compat/src"
    for bundle in $3; do
        (cd "$BUILD/classes/compat/$name" && "$JAR" --extract --file "$bundle" && rm -f META-INF/MANIFEST.MF)
    done
    if [[ -d "$compat/resources" ]]; then
        cp -r "$compat/resources/." "$BUILD/classes/compat/$name/"
    fi
}
# build_example <name>
build_example() {
    compile_java "$BUILD/classes/$1" "$CLASSPATH_LIBS" "examples/$1/src"
    cp -r "examples/$1/resources/." "$BUILD/classes/$1/"
}

step library "" cargo build --release --locked -p openbukkit-jvm
step bindgen "library" cargo run --release --locked -q -p openbukkit-jvm --bin openbukkit-jvm-bindgen -- --check openbukkit-jvm/java/src
step jvm "" compile_java "$BUILD/classes/jvm" "" openbukkit-jvm/java/src
step nms "" compile_java "$BUILD/classes/nms" "$CLASSPATH_LIBS:$CLASSPATH_MC" nms/src
step bukkit "jvm nms" build_bukkit
for compat in compat/*/; do
    name="$(basename "$compat")"
    fetch_compat "$name"
    STUBS=""
    needs="jvm bukkit"
    if [[ -d "$compat/stubs" ]]; then
        # Compile-time stand-ins of types the plugin makes at run time (never in the jar).
        step "stubs-$name" "" compile_java "$BUILD/stubs/$name" "" "$compat/stubs"
        STUBS=":$BUILD/stubs/$name"
        needs="$needs stubs-$name"
    fi
    step "compat-$name" "$needs" build_compat "$name" \
        "$BUILD/classes/jvm:$BUILD/classes/bukkit:$CLASSPATH_LIBS:$CLASSPATH_COMPAT:$CLASSPATH_MC$STUBS" "$BUNDLE_COMPAT"
done
step hello "" build_example hello
step bench "" build_example bench
run_steps
report_steps build

DIST="$BUILD/dist/plugins"
rm -rf "$BUILD/dist"
mkdir -p "$DIST/openbukkit"
cp package/plugin.toml "$DIST/openbukkit/"
case "$(uname -s)" in
    Darwin) LIBRARY=libopenbukkit_jvm.dylib ;;
    MINGW* | MSYS* | CYGWIN*) LIBRARY=openbukkit_jvm.dll ;;
    *) LIBRARY=libopenbukkit_jvm.so ;;
esac
cp "target/release/$LIBRARY" "$DIST/openbukkit/"
pids=()
"$JAR" --create --file "$DIST/openbukkit/openbukkit-jvm.jar" -C "$BUILD/classes/jvm" . &
pids+=($!)
"$JAR" --create --file "$DIST/openbukkit/openbukkit.jar" -C "$BUILD/classes/bukkit" . &
pids+=($!)
"$JAR" --create --file "$DIST/openbukkit/nms.jar" -C "$BUILD/classes/nms" . &
pids+=($!)
mkdir -p "$DIST/openbukkit/compat"
for compat in "$BUILD"/classes/compat/*/; do
    "$JAR" --create --file "$DIST/openbukkit/compat/openbukkit-compat-$(basename "$compat").jar" -C "$compat" . &
    pids+=($!)
done
"$JAR" --create --file "$DIST/HelloBukkit.jar" -C "$BUILD/classes/hello" . &
pids+=($!)
"$JAR" --create --file "$DIST/VBench.jar" -C "$BUILD/classes/bench" . &
pids+=($!)
for pid in "${pids[@]}"; do
    wait "$pid"
done
echo "built $DIST"
