package io.github.firstagentdev.byezapret

/** Which selected service (domain group) a host belongs to. The longest matching suffix wins. */
internal class ServiceHosts(private val serviceBySuffix: Map<String, String>) {
    /** Nothing is selected. */
    val isEmpty: Boolean get() = serviceBySuffix.isEmpty()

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

        /** [domains] come with the start of the strategy. The saved groups only tell the name of the service. */
        fun of(domains: Collection<String>, store: DomainSetStore): ServiceHosts {
            val groups = (store.load() as? DomainSetRead.Valid)?.selection?.groups.orEmpty()
            val services = groups.sortedBy { it.enabled }.flatMap { group -> // a domain of two groups belongs to the enabled one
                group.includeDomains.mapNotNull { (DomainSetStore.normalize(it) as? NormalizeResult.Normalized)?.domain?.to(group.id) }
            }.toMap()
            return ServiceHosts(domains.associateWith { services[it] ?: CUSTOM })
        }
    }
}
