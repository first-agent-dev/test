package io.github.firstagentdev.byezapret

/**
 * rc16 (D-rc16-4): the two questions a stop and a start must answer the same way everywhere.
 *
 * 1. **Is there anything to stop?** The service instance's existence is the answer - not `isActive`.
 *    rc14/rc15 asked `isActive`, which is published only after the listener is bound, so a Stop tapped
 *    during STARTING answered "stopped" without ever delivering `ACTION_STOP`; the start task then
 *    bound the socket, marked the persistent ACTIVE flag and announced READY with a generation the UI
 *    had already abandoned.
 * 2. **May this run become visible?** Only while nobody stopped it and it still owns the run token.
 *    The old code checked that at task entry and after bind, but not at the one moment that matters -
 *    just before `isActive` / the ACTIVE flag / READY were published.
 *
 * Both answers are pure functions so the policy is pinned on the JVM; the service supplies the facts.
 */
internal object TgRunLifecycle {
    enum class StopAction {
        /** A service instance exists: deliver `ACTION_STOP` and let it decide. */
        DISPATCH,

        /** No instance exists: there is nothing to stop, answer `RESULT_STOPPED` directly. */
        ANSWER_STOPPED,
    }

    fun stopAction(serviceAlive: Boolean): StopAction =
        if (serviceAlive) StopAction.DISPATCH else StopAction.ANSWER_STOPPED

    /** The run may publish its state only when it is still the owner and no stop was requested. */
    fun mayPublish(stopRequested: Boolean, ownsToken: Boolean): Boolean = !stopRequested && ownsToken
}
