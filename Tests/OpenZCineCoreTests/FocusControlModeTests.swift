import OpenZCineCore
import Testing

struct FocusControlModeTests {
    @Test func activeAndUnconfirmedMovementCannotChangeMode() {
        var state = FocusRackState()
        state.busy = true
        #expect(!FocusControlModePolicy.canChange(rack: state))
        state.busy = false
        state.capabilities.canStop = true
        #expect(!FocusControlModePolicy.canChange(rack: state))
        state.capabilities.canStop = false
        state.phase = .stopUnconfirmed
        #expect(!FocusControlModePolicy.canChange(rack: state))
    }

    @Test func pendingStopOrExternalCommandCannotChangeMode() {
        #expect(!FocusControlModePolicy.canChange(rack: nil, stopPending: true))
        #expect(!FocusControlModePolicy.canChange(rack: nil, externalFocusIdle: false))
        #expect(FocusControlModePolicy.canChange(rack: nil))
    }
}
