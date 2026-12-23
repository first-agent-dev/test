package io.github.firstagentdev.byezapret

/** Which selected service (domain group) a host belongs to. The longest matching suffix wins. */
internal class ServiceHosts(private val serviceBySuffix: Map<String, String>) {
    fun serviceOf(host: String): String? {
        var suffix = host.trimEnd('.').lowercase()
        while (suffix.isNotEmpty()) {
            serviceBySuffix[suffix]?.let { return it }
            suffix = suffix.substringAfter('.', "")
        }
        return null
    }

    companion object {
        const val CUSTOM = "custom"

        /** Exactly the domains the engine receives: enabled groups minus exclusions, plus the user's own domains. */
        fun of(store: DomainSetStore): ServiceHosts {
            val selection = (store.load() as? DomainSetRead.Valid)?.selection ?: return ServiceHosts(emptyMap())
            val active = (store.compile(selection) as? CompileResult.Compiled)?.scope?.effectiveDomains.orEmpty().toSet()
            val sources = selection.customDomains.map { it to CUSTOM } +
                selection.groups.filter { it.enabled }.flatMap { group -> group.includeDomains.map { it to group.id } }
            return ServiceHosts(
                sources.mapNotNull { (raw, service) ->
                    (DomainSetStore.normalize(raw) as? NormalizeResult.Normalized)?.domain
                        ?.takeIf { it in active }?.let { it to service }
                }.toMap(),
            )
        }
    }
}
