package io.github.firstagentdev.byezapret

/** CT-I07-1.6: without a domain list the engine treats all traffic, so the user is asked to choose services. */
internal object EmptySelectionNotice {
    fun isNeeded(engineArguments: List<String>): Boolean =
        ByedpiHostlist.hostlistTextFromArgv(engineArguments).isBlank()
}
