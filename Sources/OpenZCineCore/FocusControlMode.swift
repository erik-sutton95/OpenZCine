/// A focus pull cannot take over a timed move until the camera is ready.
public enum FocusControlModePolicy {
    /// A mode change cannot retire an active move, an unsettled stop, or a pending external command.
    public static func canChange(
        rack: FocusRackState?, stopPending: Bool = false, externalFocusIdle: Bool = true
    ) -> Bool {
        guard !stopPending, externalFocusIdle else { return false }
        guard let rack else { return true }
        return !rack.busy && !rack.capabilities.canStop && rack.phase != .stopUnconfirmed
            && !rack.reconnectRequired
    }
}
