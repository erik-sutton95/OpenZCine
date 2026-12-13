# Timed Rack in the Focus Panel

In live view, open **FOCUS**, enable **Focus pull** and choose **Edit**. The panel has
three modes. **PULL** advances between picture points with **Next**. **SEQ** plays the
points with a hold before each advance. In both, the camera controls AF speed. Choose
**TIMED** for a pair of relative lens positions with a duration and an optional start delay.
The picture points and the lens positions are separate.

## Set A and B

1. Connect the camera in movie mode. Stop recording, keep the zoom fixed and select
   **TIMED**. Wait for the camera settings and a fresh live image.
2. Check the first subject for sharpness. Tap the empty **A** slot to save this position.
3. Choose **Near** or **Far**, then tap **1**, **10** or **100** to move that many steps.
   Choosing the direction alone leaves the lens still. Watch the live image and use smaller
   steps as the second subject comes into focus. Wait for the move to settle and save **B**.
4. Hold a slot to replace its mark. Tapping a saved slot moves to it immediately, ignoring
   the duration and delay. Use **Reset** to start over.

Each step counts a confirmed lens command. Marks are relative to the current session.
Check both subjects again if you change zoom, lens or focus settings.

## Rehearse and record

Open **RAMP** and use the dials to set **Duration** (0.1 to 120 seconds) and **Start delay**
(0 to 120 seconds). The delay starts after the camera passes the initial safety checks.
Use **Options** to save or load a timing template. Loading one clears the marks and leaves
the lens still. Saved timing never restores a position or starts a move.

With the lens at B, choose **Rehearse B to A**. Check the result on the actual lens, then
start recording separately and choose **Run A to B** for the return. The move starts at its
named source. Use the saved slot to reposition first if necessary. Neither action operates
the record button.

- **Prepare lens** is optional. With recording confirmed stopped and the lens at a mark,
  this makes a single pass to the opposite mark. It measures the cost of different command
  sizes within the span. Check the destination for sharpness. There is no automatic return.
- The displayed duration is a target. If the lens or a safety read takes longer, the
  controller extends the schedule and warns instead of rushing the remaining commands.
  The estimate and measured command times cannot prove optical arrival or smoothness.
- **Pause** lets an outstanding command settle. **Resume** continues the remaining delay
  or movement. **Stop** cancels future commands and requests a camera stop. Wait for the
  outcome before moving focus again. The lens stays where it stops.
- Locking cancels a queued start or countdown. During movement **Pause** and **Stop** stay
  available under lock. Unlock before resuming. Unlocking alone starts nothing.
- Stopping recording cancels the rack. Starting recording during preparation cancels that
  pass. Backgrounding, leaving live control or losing camera authority also interrupts work.

Use **Done** to keep the transport visible. Drag the shared Focus Panel to move it. Portrait
and landscape positions are stored separately when the drag ends. Leaving **TIMED** discards
its session marks. The panel cannot hand control to another mode during movement or an
unconfirmed stop.

## Camera settings and recovery

Selecting **TIMED** temporarily requests AF-S, Auto-area AF and subject detection Off.
The app confirms the original values and each change on the same connection. Setup waits for
confirmed recording stop, idle commands, a fresh camera frame and camera readiness. A read
of settings alone never authorizes a lens move. A failed setup can be retried explicitly.

On exit the app restores only settings it changed and still owns. A manual picker choice or
observed camera change releases that setting. Restoration waits for recording and focus work
to stop and for focus to settle. It never follows the operator to a new connection.

Switching the camera to photo mode closes TIMED. Once the lens and any pending write
have stopped, you can use stills focus, PULL and SEQ. Movie AF restoration waits until
you return to video and the camera reports fresh movie settings and a known focus result.
Continuous AF also needs to confirm focus.

A fresh image cannot recover the step count after an external focus action or partial move.
If the camera confirms readiness but displacement is unknown, reset both marks. If readiness
is unconfirmed, reconnect before setting new marks. Hiding or reopening the panel cannot
clear that requirement.

## Timing and verification

Both apps use the Swift controller and the SDK's standard polling cadence. The controller
serializes periodic safety reads with movement, reserving time for them on longer pulls.
It waits for fresh accepted evidence before sending the next command. Compatible successful
command timings can be reused for the same camera, transport, lens, zoom and focus configuration.
No position or movement permission is inferred from those measurements.

Run `just focus-rack-test` for the shared regressions. Use `just check`, `just native-check`
and `just android-check` for the repository and platform checks. The
[physical qualification matrix](investigations/focus-rack-qualification.md) remains open.
