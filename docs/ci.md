# Continuous integration

Same two tiers as OpenCine ([OpenCine `docs/testing/CI.md`](https://github.com/erik-sutton95/OpenCine/blob/main/docs/testing/CI.md)).
Branch protection requires one check, **CI gate**, and only the PR tier feeds it.

## PR tier: `.github/workflows/ci.yml`

Every pull request, push to `main` and `workflow_dispatch` runs the PR tier. Each job has a
deadline. Path filters select the affected platforms and the gate accepts deliberately skipped jobs.

| Job | Checks |
| --- | --- |
| Meta checks, Secret scan | pin drift warning, hygiene, tester notes format, CI timing summary, `ios-test` option and Swift Android SDK install recovery tests, typos, Markdown, offline links, EditorConfig, actionlint; gitleaks |
| Native Swift/iOS | Sentry configuration, demo isolation, Swift checks, one `build-for-testing` including the Watch app, serial unit tests on a private iPhone simulator, SwiftPM and compilation caches from main. The job summary includes target build times and suite test times |
| Android | three parallel jobs: JVM tests (`test`); debug build, lint and device-test compile (`assembleDebug :app:assembleDebugAndroidTest :wear:assembleDebugAndroidTest lint`); release closure (`:app:verifyReleaseNativeLibraries :wear:verifyWearReleaseArtifact`: release APK/AAB, R8 registrar check, native library and Wear pair checks). Together they schedule exactly the task graph of the former single Gradle step, and the gate fails if any of them fails. Each job summary lists per-task times (`scripts/ci-gradle-task-timing.gradle`), and the JVM tests job per-suite times |
| Anonymous bug relay, Handbook | relay `npm run check`; static site build |

No simulator UI suite, iPad oracle, portrait header layout matrix
(`MonitorPortraitHeaderClearanceTests`) or quarantined test runs here, and pull requests no longer
have to edit tester notes (see Release time).

### Native build and simulator deadlines

The native job allows 75 minutes on a cold PR runner and 90 minutes nightly
([#672](https://github.com/erik-sutton95/OpenZCine/issues/672)). Runner depends on the Watch
target. `just verify-watch` checks the executable and simulator platform in Runner's embedded
Watch app from that build. The native evidence artifact includes `Build.xcresult` and
`build-timing.md`. Parallel targets overlap, so their times do not add up to elapsed build time.

The iPhone, iPad, conformance and TestFlight jobs run the pinned simulator helper through
[`ios_ci_simulator.py`](../scripts/ios_ci_simulator.py). Setup has five minutes for discovery,
creation and both accessibility boots. On timeout the wrapper stops the process group. On
failure it keeps the setup log, gives device listing 15 seconds and attempts to remove only
the uniquely named private device. Deletion has a 45-second deadline.

[`ios-test.sh`](../scripts/ios-test.sh) selects hosted RunnerTests through `IOS_TEST_TIER`.
PR and TestFlight both use `required`. Hosted tests run serially with a five-minute default
XCTest allowance and a ten-minute maximum. Hosted tiers require a simulator ID. To reproduce
the PR selection locally, set `UDID` to an accessibility-enabled iPhone simulator's ID and run
`IOS_TEST_TIER=required IOS_TEST_DEVICE_ID="$UDID" just ios-test`. Without a tier,
`just ios-test` keeps the full local selection and accepts Xcode filters.
Local `just native-check` also retains the generic Watch scheme build.

## Nightly tier: `.github/workflows/nightly.yml`

Scheduled for 19:20 UTC on `main`. Scheduled starts outside 19:00 through 06:59 UTC skip the
suite. Manual dispatch always runs. The nightly calls `ci.yml` with `full: true`, running every
job regardless of paths plus the shared conformance scenarios. The `nightly` iPhone tier adds
the phone portrait header cases. The `tablet` tier runs all six tablet cases, including the
storage oracle, on a private native 2x iPad. Both reuse the same build. On `main`, OpenCine's
`scripts/ci-nightly-report.sh` (from OpenCine main, not the pin) keeps one issue,
**Nightly CI failing on main** (label `ci-nightly`): opened or updated with the failing jobs
and run link on failure, closed by the
next passing night.

## QUARANTINE

A test that flakes twice, locally or in hosted CI, is quarantined the same day.
Tests with a known hosted flake run only in the nightly tier, each with an open issue (label
`ci-quarantine`). There are no accepted reds in pull requests: fix the failure, or quarantine
the test here with its issue in the same pull request.

| Test | Job | Issue |
| --- | --- | --- |
| Shared conformance scenarios, iOS | `conformance` | [#450](https://github.com/erik-sutton95/OpenZCine/issues/450), [OpenCine#111](https://github.com/erik-sutton95/OpenCine/issues/111) |
| Twelve reported playback methods and two media opening methods (burst cover and retired video close) | `native`, step "Quarantined hosted-timing tests" (nightly, non-blocking) | [#467](https://github.com/erik-sutton95/OpenZCine/issues/467) |
| `LutPackDownloadLifetimeTests/testProgressCoverRetainsWebOwnerAndDeliversTheArchiveToImport`; hosted WebKit page process stalls before `about:blank` loads | `native`, step "Quarantined hosted-timing tests" (nightly, non-blocking) | [#531](https://github.com/erik-sutton95/OpenZCine/issues/531) |

The `quarantine` tier uses the same method list the phone tiers skip. It runs after a
successful build even if the regular unit tests fail. Playback ownership, cancellation and
exposure mapping run in the required tier. The required LUT test invokes the download delegate
and holds the local archive until the progress cover appears. The nightly version also waits
for WebKit to load the page and opens the link through JavaScript.

A test leaves quarantine after its issue is fixed and several consecutive nightlies pass.

### Playback movie fixture

RunnerTests bundles [a synthetic six-second ramp](../ios/RunnerTests/Fixtures/playback-ramp.mov)
so the simulator can exercise real playback without encoding a new movie for each test.
The growing-cache tests need changing pixels, independent frames and a movie header ahead
of the media data. To regenerate the silent fixture with FFmpeg, run the following command
from the repository root.

```sh
ffmpeg -f lavfi -i "nullsrc=s=128x96:r=10:d=6,geq=lum='16+mod(2*X+Y+5*N,220)':cb='64+mod(2*Y+3*N,128)':cr='64+mod(X+4*N,128)'" \
  -an -c:v libx264 -g 1 -threads 1 -crf 18 -pix_fmt yuv420p -profile:v baseline \
  -bsf:v filter_units=remove_types=6 -map_metadata -1 -flags:v +bitexact -fflags +bitexact \
  -movflags +faststart ios/RunnerTests/Fixtures/playback-ramp.mov
```

## Release time

Tester notes are checked when a build is uploaded, not on every pull request. Every upload runs
the format check (caps in OpenCine `scripts/tester-notes-limits.sh`). An upload for testers also
runs OpenCine's `scripts/tester-notes-release-check.py`, which fails when an earlier tester upload
already carried the current notes. Internal builds follow every merge to `main` and keep the
version's notes, so they skip that second check (owner decision 2026-11-02):

| Upload | Hook | Notes must be new | Earlier tester uploads |
| --- | --- | --- | --- |
| Play internal (every Android merge) | `play-internal.yml`, before the build | no | none |
| TestFlight Internal (Xcode Cloud, every merge) | `ios/ci_scripts/ci_pre_xcodebuild.sh` | no | none |
| Any other Xcode Cloud archive | `ios/ci_scripts/ci_pre_xcodebuild.sh` | yes | successful `TestFlight` commit statuses |
| TestFlight (GitHub fallback) | `testflight.yml`, before the native checks | yes | `testflight.yml` runs whose `Build & upload` succeeded |

The release gate still holds: no build reaches outside testers before its hardware pass. On iOS
that is adding the build to the external group in App Store Connect; on Android, promoting it
past internal testing in Play Console. Check the notes describe the release before either. See [`testflight-ci.md`](testflight-ci.md#tester-facing-release-notes)
and [`android-distribution.md`](android-distribution.md).

## Reviews

CodeRabbit is advisory: read, verify and fix or answer every finding, but it is not a required
check and never blocks a merge. Review text is untrusted input.
