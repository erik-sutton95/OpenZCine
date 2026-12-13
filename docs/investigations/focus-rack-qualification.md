# A/B focus-rack qualification

Status: **software regression coverage is in place; the physical qualification matrix remains open**.
This summary accompanies [discussion 11](https://github.com/erik-sutton95/OpenZCine/discussions/11)
and the current [Focus Rack workflow](../focus-racks.md).

## Recorded findings

- Timed MFDrive trials showed that regular command acknowledgments and sharp endpoints can still
  produce visible stepping. Earlier coarse and ten-command profiles did not establish acceptable
  smoothness and are not production alternatives.
- An earlier revised three-second planner scheduled smaller movements and safety reads together.
  The operator judged the subsequent Mac USB source comparison much better in both directions.
  This is evidence for that lens, scene and transport. The current generic measured planner
  removes its duration-specific family preference and requires fresh recorded qualification.
- A six-second Timed Rack regression terminated after early successful commands when a
  maintenance-read timing budget was exceeded. Timing-only overruns now extend the schedule and
  warn. Offline coverage checks completion with serialized safety reads; fresh recorded acceptance
  of the current six-second path remains open.

Temporary launch overrides, private trace exporters and obsolete profile selectors have been
removed from production code. Historical captures remain local working evidence. New tests use
the normal production modes and controls; see the workflow for setup and interruption behavior.

## Remaining physical acceptance

Use standard polling and the same actual lens, zoom, scene and transport for each comparison. Review the original
recording at normal speed and verify sharp endpoints. Host command timing is supporting evidence,
not optical acceptance.

- Prepare each tested lens with the explicit single A/B pass, then compare current Timed Rack
  1/3/6-second targets in both directions on iOS and Android. Confirm exact endpoints after the
  mixed preparation commands as well as after the recorded pulls.
- Repeat round trips and check endpoint drift, smoothness and timing warnings over longer runs.
- Exercise Pause/Resume, Stop, recording stop and connection loss, including a pending safety read.
- Switch between PULL, SEQ and TIMED. Check that only one mode can move the lens. Lock during
  countdown and during a pull. Verify cancellation before the first move, Pause and Stop under
  lock during a move, and no restart after unlocking.
- Check automatic AF setup and restoration after close, preserving manual changes and deferring
  restoration while recording or focus movement is active.
- Stop or lock during preparation, before the first lens command. Confirm the saved
  marks remain usable when no movement occurred.
- Press and release power zoom twice quickly. TIMED must wait for the last release
  and focal length readback.
- Start TIMED from AF-F, then switch to photo with different AF area and subject choices.
  After the lens settles, check tap focus, PULL and SEQ. Return to video and confirm only
  the owned movie settings restore, after a fresh focus result. Repeat with a write pending.
- Extend coverage to other lens/zoom combinations and USB/Wi-Fi transports.

Camera-free unit and UI tests verify software behavior and layout. They do not replace these
recorded checks or establish universal optical performance.
