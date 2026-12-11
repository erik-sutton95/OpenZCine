import CoreGraphics
import MonitorUI
import OpenCineMotion
import OpenZCineCore
import Testing

@testable import Runner

/// The level gauge is a HUD instrument: its tracks seat against the VISIBLE feed area (content
/// rect ∩ on-screen bounds), unlike the framing aids that stay pixel-exact with the content even
/// when portrait fill or de-squeeze widen it past the screen.
@MainActor
@Suite("Level gauge seats")
struct LevelGaugeSeatTests {

    private static func frames(
        feed: CGRect, visibleBounds: CGRect, isPortrait: Bool, bottomChrome: CGFloat
    ) -> (roll: CGRect, tilt: CGRect) {
        MonitorLevelGeometry.frames(
            feed: feed,
            viewport: FeedLevelView.gaugeViewport(visibleBounds, bottomChrome: bottomChrome),
            portrait: isPortrait)
    }

    @Test("Landscape: fully visible feed seats against the feed itself")
    func landscapeFullyVisible() {
        let feed = CGRect(x: 40, y: 0, width: 800, height: 390)
        let screen = CGRect(x: 0, y: 0, width: 874, height: 402)
        let seats = Self.frames(
            feed: feed, visibleBounds: screen, isPortrait: false, bottomChrome: 0)
        #expect(seats.roll.midX == feed.midX)
        #expect(seats.roll.midY == feed.maxY - MonitorLevelGeometry.rollLiftLandscape)
        #expect(seats.tilt.midY == feed.midY)
        #expect(feed.contains(seats.roll) && feed.contains(seats.tilt))
    }

    @Test("Portrait fit: feed band fully visible, roll hugs the band bottom")
    func portraitFit() {
        let feed = CGRect(x: 0, y: 0, width: 402, height: 226)
        let bounds = CGRect(x: 0, y: 0, width: 402, height: 226)
        let seats = Self.frames(
            feed: feed, visibleBounds: bounds, isPortrait: true, bottomChrome: 0)
        #expect(seats.roll.midX == feed.midX)
        #expect(seats.roll.midY == feed.maxY - MonitorLevelGeometry.rollLiftPortrait)
        #expect(seats.tilt.midY == feed.midY)
        #expect(seats.tilt.maxX <= feed.maxX)
    }

    @Test("Portrait fill: over-widened content clamps both tracks to the visible rect")
    func portraitFillOverWidened() {
        // Content over-widened to height * 16/9; the visible slice is the screen-width window
        // centred in it (overlay-local coordinates).
        let feed = CGRect(x: 0, y: 0, width: 1000, height: 560)
        let visible = CGRect(x: 299, y: 0, width: 402, height: 560)
        let seats = Self.frames(
            feed: feed, visibleBounds: visible, isPortrait: true, bottomChrome: 64)
        // Pitch track lands inside the visible window, not at the clipped-away content edge.
        #expect(seats.tilt.minX >= visible.minX && seats.tilt.maxX <= visible.maxX)
        // Roll track centres on the visible window and clears the fill capture strip (64) plus
        // the portrait bottom hug.
        #expect(seats.roll.midX == visible.midX)
        #expect(seats.roll.midY == visible.maxY - 64 - MonitorLevelGeometry.rollLiftPortrait)
        #expect(seats.roll.maxY <= visible.maxY - 64)
        #expect(seats.roll.minX >= visible.minX && seats.roll.maxX <= visible.maxX)
    }

    @Test("Portrait fill + de-squeeze: seats stay inside both the image and the screen")
    func portraitFillDesqueezed() {
        // De-squeeze shrinks the over-widened content to a centred sub-rect that can still be
        // wider than the screen; the seat is the intersection of the two.
        let desqueezed = CGRect(x: 125, y: 0, width: 750, height: 560)
        let visible = CGRect(x: 299, y: 0, width: 402, height: 560)
        let seats = Self.frames(
            feed: desqueezed, visibleBounds: visible, isPortrait: true, bottomChrome: 64)
        #expect(seats.tilt.maxX <= min(desqueezed.maxX, visible.maxX))
        #expect(seats.tilt.minX >= max(desqueezed.minX, visible.minX))
        #expect(seats.roll.midX == visible.midX)
    }

    @Test("Degenerate visible bounds fall back to the feed rect")
    func degenerateVisibleBounds() {
        let feed = CGRect(x: 0, y: 0, width: 800, height: 450)
        let disjoint = CGRect(x: 2000, y: 2000, width: 10, height: 10)
        let seats = Self.frames(
            feed: feed, visibleBounds: disjoint, isPortrait: false, bottomChrome: 0)
        #expect(seats.roll.midX == feed.midX)
        #expect(seats.roll.midY == feed.maxY - MonitorLevelGeometry.rollLiftLandscape)
        #expect(seats.tilt.midY == feed.midY)
        #expect(feed.contains(seats.roll) && feed.contains(seats.tilt))
    }

    @Test("Visible bounds: screen intersection recovers the clip window in overlay-local space")
    func visibleBoundsIntersection() {
        // Portrait fill on a 402pt-wide screen: content 1000pt wide, centred, so its global
        // origin sits 299pt off-screen to the left.
        let contentGlobal = CGRect(x: -299, y: 52, width: 1000, height: 560)
        let visible = FeedAlignedAssists.visibleBounds(
            contentGlobal: contentGlobal,
            size: CGSize(width: 1000, height: 560),
            screen: CGRect(x: 0, y: 0, width: 402, height: 874))
        #expect(visible == CGRect(x: 299, y: 0, width: 402, height: 560))
    }

    @Test("Visible bounds: no scene or a disjoint screen falls back to the full content bounds")
    func visibleBoundsFallback() {
        let size = CGSize(width: 800, height: 450)
        let content = CGRect(origin: .zero, size: size)
        #expect(
            FeedAlignedAssists.visibleBounds(contentGlobal: content, size: size, screen: nil)
                == content)
        #expect(
            FeedAlignedAssists.visibleBounds(
                contentGlobal: CGRect(x: 5000, y: 5000, width: 800, height: 450), size: size,
                screen: CGRect(x: 0, y: 0, width: 402, height: 874))
                == content)
    }
}

/// OpenCine#467: the camera's level shows core's bubble near plumb; the phone's tilt never does.
@MainActor
@Suite("Level bubble near plumb")
struct LevelBubbleTests {
    @Test("A level camera keeps the chosen horizon or gauge")
    func levelCameraKeepsItsStyle() {
        var world = LevelReading()
        world.ingest(rollDeg: 4, tiltDeg: -10, now: 0)
        #expect(
            FeedLevelView.display(style: .horizon, roll: 4, pitch: -10, world: world, now: 0)
                == .horizon(rollDeg: 4))
        #expect(
            FeedLevelView.display(style: .gauge, roll: 4, pitch: -10, world: world, now: 0)
                == .gauges(rollDeg: 4, tiltDeg: -10))
    }

    @Test("Pointing near straight down shows the bubble in either style")
    func plumbShowsTheBubble() {
        var world = LevelReading()
        world.ingest(rollDeg: 0, tiltDeg: -80, now: 0)
        for style in [AssistConfiguration.Level.Style.horizon, .gauge] {
            guard
                case .bubble(let x, let y) = FeedLevelView.display(
                    style: style, roll: 0, pitch: -80, world: world, now: 0)
            else {
                Issue.record("expected the bubble for \(style)")
                continue
            }
            #expect(abs(x) < 1e-9 && abs(y - 10) < 1e-9)
        }
    }

    @Test("The phone's tilt and a stale camera level keep the chosen style")
    func fallbackAndStaleKeepTheStyle() {
        var world = LevelReading()
        world.ingest(rollDeg: 0, tiltDeg: -80, now: 0)
        #expect(
            FeedLevelView.display(style: .horizon, roll: 0, pitch: -80, world: nil, now: 0)
                == .horizon(rollDeg: 0))
        #expect(
            FeedLevelView.display(style: .gauge, roll: 0, pitch: -80, world: world, now: 5)
                == .gauges(rollDeg: 0, tiltDeg: -80))
    }
}
