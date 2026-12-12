#!/usr/bin/env bash
# Quick check (format and lint): Rust format and clippy, generated bindings up to date, the
# interface only grows against its released layout (embedding/abi/), no
# hand-written ABI record positions, no two-letter ABI name prefix, Java compiles without
# warnings and passes Error Prone's error checks, Java is formatted (scripts/format.sh) and keeps the
# size limits (scripts/SizeCheck.java), API signatures match, Paper's additions to Mojang's
# classes are built or listed.
# The steps run in parallel as far as they depend on each other, and every step runs (a step whose
# input failed is skipped); the failed steps' output follows, then the time of each step.
# Compiled classes are kept in the cache under a hash of everything the compiler reads (sources,
# class path, compiler and flags) and reused while it is the same; files whose content passed the
# format and size checks before are not checked again.
# SPDX-License-Identifier: Apache-2.0
source "$(dirname "$0")/env.sh"
fetch_java_tools
fetch_libraries
fetch_minecraft
fetch_paper
fetch_legacy_api
JAVA_ANALYSIS=1
LOGS="$BUILD/check/logs"
STORE="$CACHE/quick-check"
mkdir -p "$STORE"
# Classes nobody used for a day.
find "$STORE" -mindepth 1 -maxdepth 1 -mmin +1440 -exec rm -rf {} + 2>/dev/null || true

# Everything of the compiler besides the sources and the class path.
COMPILER_KEY="$({
    realpath "$JAVA_HOME"
    cat "$JAVA_HOME/release"
    echo "$JAVA_RELEASE $JAVA_ANALYSIS $ERRORPRONE_CP"
    declare -f compile_java javac_classes
} | sha256sum | cut -c1-32)"
declare -A CLASSES # step -> its output folder in the store
declare -A KEY_OF  # output folder -> its key
# classes <step> <class path> <source dir>...: the output folder of a compile step, named by its key.
classes() {
    local step="$1" cp="$2" key entry entries=() jars=()
    shift 2
    IFS=: read -r -a entries <<<"$cp"
    for entry in "${entries[@]}"; do
        if [[ -n "$entry" && -z "${KEY_OF[$entry]:-}" ]]; then
            jars+=("$entry")
        fi
    done
    key="$({
        echo "$COMPILER_KEY"
        for entry in "${entries[@]}"; do
            [[ -n "$entry" && -n "${KEY_OF[$entry]:-}" ]] && echo "classes ${KEY_OF[$entry]}"
        done
        if ((${#jars[@]} > 0)); then
            stat -c 'jar %n %s %Y' -- "${jars[@]}"
        fi
        find "$@" -name '*.java' -print0 | sort -z | xargs -0 -r sha256sum
    } | sha256sum | cut -c1-32)"
    CLASSES[$step]="$STORE/$step-$key"
    KEY_OF[$STORE/$step-$key]="$key"
}
# compile <step> <class path> <source dir>...: compiles into the step's folder unless it is there.
compile() {
    local out="${CLASSES[$1]}"
    if [[ -d "$out" ]]; then
        touch "$out"
        echo "unchanged, compiled before: $out"
        return 0
    fi
    compile_java "$out.tmp.$BASHPID" "$2" "${@:3}"
    # Another checkout may have stored the same classes meanwhile.
    mv -T "$out.tmp.$BASHPID" "$out" 2>/dev/null || rm -rf "$out.tmp.$BASHPID"
}

# Size limits: only the files whose content has not passed this SizeCheck.java.
size_check() {
    mapfile -t files < <(find bukkit nms openbukkit-jvm/java compat examples scripts embedding/java/src -name '*.java')
    unchecked_files size "$(cat scripts/SizeCheck.java "$JAVA_HOME/release" | sha256sum | cut -c1-16)" "${files[@]}"
    if ((${#UNCHECKED[@]} > 0)); then
        "$JAVA" -Xmx256m scripts/SizeCheck.java "${UNCHECKED[@]}"
        passed_files
    fi
}

step provenance "" python3 scripts/provenance.py headers
step format "" bash scripts/format.sh --check
step size "" size_check
step names "" bash scripts/names.sh
step rustfmt "" cargo fmt --all -- --check
step clippy "" cargo clippy --workspace --all-targets -- -D warnings
step bindgen "" cargo run -q -p openbukkit-jvm --bin openbukkit-jvm-bindgen -- --check --baseline embedding/abi \
    --header embedding/include/soulshale.h --conformance embedding/conformance openbukkit-jvm/java/src
step abi-offsets "" python3 scripts/abi_offsets.py

classes jvm "" openbukkit-jvm/java/src
step jvm "" compile jvm "" openbukkit-jvm/java/src
classes nms "$CLASSPATH_LIBS:$CLASSPATH_MC" nms/src nms/test
step nms "" compile nms "$CLASSPATH_LIBS:$CLASSPATH_MC" nms/src nms/test
# Paper's additions to Mojang's classes: NMS mode builds each one or lists it as open, and every
# member it adds resolves (Paper's signature, existing targets).
step paper-additions "nms" "$JAVA" scripts/PaperAdditions.java "$PAPER_SERVER_JAR" "$MC_SERVER_JAR" "${CLASSES[nms]}" nms/paper-additions.txt
BUKKIT_CP="${CLASSES[jvm]}:${CLASSES[nms]}:$CLASSPATH_LIBS:$CLASSPATH_MC"
classes bukkit "$BUKKIT_CP" bukkit/src bukkit/test
step bukkit "jvm nms" compile bukkit "$BUKKIT_CP" bukkit/src bukkit/test
# Signatures (full descriptors): the layer serves the API's, and every older API member that
# changed is adapted or listed as removed.
step api-coverage "bukkit" bash scripts/api-coverage.sh --check "${CLASSES[bukkit]}"
step api-signatures "bukkit" "$JAVA" scripts/ApiSignatures.java "$CLASSPATH_LEGACY_API" "$CLASSPATH_LIBS" "${CLASSES[bukkit]}" scripts/api-signatures-baseline.txt
for compat in compat/*/; do
    name="$(basename "$compat")"
    fetch_compat "$name"
    STUBS=""
    needs="jvm bukkit"
    if [[ -d "$compat/stubs" ]]; then
        classes "stubs-$name" "" "$compat/stubs"
        step "stubs-$name" "" compile "stubs-$name" "" "$compat/stubs"
        STUBS=":${CLASSES[stubs-$name]}"
        needs="$needs stubs-$name"
    fi
    cp="${CLASSES[jvm]}:${CLASSES[bukkit]}:$CLASSPATH_LIBS:$CLASSPATH_COMPAT:$CLASSPATH_MC$STUBS"
    classes "compat-$name" "$cp" "$compat/src"
    step "compat-$name" "$needs" compile "compat-$name" "$cp" "$compat/src"
done
EXAMPLES="examples/hello/src examples/bench/src examples/probe/src examples/behave/src examples/registries/src examples/containers/src examples/clientviews/src"
# shellcheck disable=SC2086
classes examples "$CLASSPATH_LIBS" $EXAMPLES
# shellcheck disable=SC2086
step examples "" compile examples "$CLASSPATH_LIBS" $EXAMPLES
classes examples-packets "$CLASSPATH_LIBS:${CLASSES[compat-protocollib]}" examples/packets/src
step examples-packets "compat-protocollib" compile examples-packets "$CLASSPATH_LIBS:${CLASSES[compat-protocollib]}" examples/packets/src

run_steps
report_steps "quick check"
echo "quick check passed"
