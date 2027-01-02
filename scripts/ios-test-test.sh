#!/usr/bin/env bash
# Regression tests for scripts/ios-test.sh, against a stand-in xcodebuild that records its calls.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
temp_dir="$(mktemp -d)"
trap 'rm -rf "$temp_dir"' EXIT

mkdir "$temp_dir/bin"
cat > "$temp_dir/bin/xcodebuild" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$XCODEBUILD_CALLS"
[ -z "${XCODEBUILD_FAIL:-}" ]
EOF
chmod +x "$temp_dir/bin/xcodebuild"
export PATH="$temp_dir/bin:$PATH" IOS_TEST_DEVICE_ID=SIM-1 XCODEBUILD_CALLS="$temp_dir/calls"
unset IOS_TEST_TIER IOS_TEST_RESULT_BUNDLE_PATH IOS_TEST_LOG_PATH IOS_TEST_DERIVED_DATA_PATH

run() {
  : > "$XCODEBUILD_CALLS"
  "$script_dir/ios-test.sh" "$@"
}

expect_calls() {
  local expected="$1"
  if [ "$(cat "$XCODEBUILD_CALLS")" != "$expected" ]; then
    printf 'Expected xcodebuild calls:\n%s\nGot:\n%s\n' "$expected" "$(cat "$XCODEBUILD_CALLS")" >&2
    exit 1
  fi
}

on_device="-project ios/Runner.xcodeproj -scheme Runner -destination platform=iOS Simulator,id=SIM-1"

# No arguments: one build for the test simulator, then the tests without rebuilding.
run
expect_calls "$on_device build-for-testing
$on_device test-without-building"

# Test-run options reach the test run alone; build options reach both calls.
run -resultBundlePath /tmp/r.xcresult -only-testing:RunnerTests/A -test-iterations 2 \
  -retry-tests-on-failure -derivedDataPath /tmp/dd OTHER_SWIFT_FLAGS=-DX
expect_calls "$on_device -derivedDataPath /tmp/dd OTHER_SWIFT_FLAGS=-DX build-for-testing
$on_device -resultBundlePath /tmp/r.xcresult -only-testing:RunnerTests/A -test-iterations 2 -retry-tests-on-failure -derivedDataPath /tmp/dd OTHER_SWIFT_FLAGS=-DX test-without-building"

# The environment's result bundle goes to the test run only.
IOS_TEST_RESULT_BUNDLE_PATH=/tmp/env.xcresult run
expect_calls "$on_device build-for-testing
$on_device -resultBundlePath /tmp/env.xcresult test-without-building"

# A failed build never starts the tests, and the failure is the script's exit status.
: > "$XCODEBUILD_CALLS"
if XCODEBUILD_FAIL=1 "$script_dir/ios-test.sh" 2>/dev/null; then
  echo "Expected a failed build to fail ios-test.sh" >&2
  exit 1
fi
expect_calls "$on_device build-for-testing"

# The log keeps both calls' output, and a failure still fails the script through the pipe.
: > "$XCODEBUILD_CALLS"
if XCODEBUILD_FAIL=1 IOS_TEST_LOG_PATH="$temp_dir/log" "$script_dir/ios-test.sh"; then
  echo "Expected a failed build to fail ios-test.sh with a log" >&2
  exit 1
fi

# An option that needs a value and has none is refused before anything runs.
: > "$XCODEBUILD_CALLS"
if "$script_dir/ios-test.sh" -resultBundlePath 2>/dev/null; then
  echo "Expected a missing option value to fail" >&2
  exit 1
fi
expect_calls ""

# TestFlight builds then runs the required tier. PR CI consumes a prior build with
# exactly the same selection, serial execution and XCTest hang guards.
IOS_TEST_TIER=required IOS_TEST_DERIVED_DATA_PATH=/tmp/dd run
release_run="$(tail -1 "$XCODEBUILD_CALLS")"
expect_calls "$on_device -derivedDataPath /tmp/dd build-for-testing
$release_run"
for option in "-test-timeouts-enabled YES" "-parallel-testing-enabled NO" \
  "-skip-testing:RunnerTests/MonitorPortraitHeaderClearanceTests"; do
  if [[ "$release_run" != *" $option "* ]]; then
    echo "Missing required test option: $option" >&2
    exit 1
  fi
done
IOS_TEST_TIER=required run --without-building -derivedDataPath /tmp/dd
expect_calls "$release_run"

# Every quarantine entry must identify a method. The nightly run must exercise
# exactly those methods, with no class-wide exclusions or lost tests.
filters() {
  tr ' ' '\n' < "$XCODEBUILD_CALLS" | sed -n "s|^-$1-testing:RunnerTests/||p" | sort
}
filters skip | grep -v '^MonitorPortraitHeaderClearanceTests$' > "$temp_dir/skipped"
if grep -Ev '^[[:alnum:]_]+/test[[:alnum:]_]+$' "$temp_dir/skipped"; then
  echo "Quarantine must name individual test methods" >&2
  exit 1
fi
IOS_TEST_TIER=quarantine run --without-building
filters only > "$temp_dir/only"
diff -u "$temp_dir/skipped" "$temp_dir/only"
grep -qx 'NikonPlaybackOwnerAdoptionTests/testPendingShareKeepsNikonPlaybackPausedUntilTheSheetCompletes' "$temp_dir/only"
grep -qx 'NikonMediaOpeningAdmissionTests/testRetiredVideoCloseReturnsToActualGallery' "$temp_dir/only"
grep -qx 'LutPackDownloadLifetimeTests/testProgressCoverRetainsWebOwnerAndDeliversTheArchiveToImport' "$temp_dir/only"

# A nightly phone run excludes only quarantine and the tablet witnesses.
IOS_TEST_TIER=tablet run --without-building
filters only > "$temp_dir/tablet"
grep -qx 'MonitorPortraitHeaderClearanceTests/testCompactDeclaredGaugeRetainsClearanceWhenSafeTopChanges' "$temp_dir/tablet"
IOS_TEST_TIER=nightly run --without-building
sort "$temp_dir/skipped" "$temp_dir/tablet" > "$temp_dir/nightly"
filters skip | diff -u "$temp_dir/nightly" -

: > "$XCODEBUILD_CALLS"
if IOS_TEST_TIER=unknown "$script_dir/ios-test.sh" 2>/dev/null; then
  echo "Expected an unknown tier to fail before starting Xcode" >&2
  exit 1
fi
expect_calls ""

# A hosted run must never fall back to discovering a random local simulator.
cat > "$temp_dir/bin/xcrun" <<'EOF'
#!/usr/bin/env bash
echo 'iPhone (OTHER) (Shutdown)'
EOF
chmod +x "$temp_dir/bin/xcrun"
if IOS_TEST_DEVICE_ID="" IOS_TEST_TIER=required "$script_dir/ios-test.sh" 2>/dev/null; then
  echo "Expected a hosted tier to require the private simulator ID" >&2
  exit 1
fi
expect_calls ""

echo "ios-test.sh tests passed."
