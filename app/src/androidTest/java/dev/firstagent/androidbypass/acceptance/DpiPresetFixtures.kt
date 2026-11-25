package dev.firstagent.androidbypass.acceptance

/** V1 contract fixture: ordered typed parameters, never shell text. */
internal object DpiPresetFixtures {
    const val REVISION = "7efde1b1296eaaa187b70e951894dde17527489c"

    const val ORDERED = """
        {"schemaVersion":1,
         "engine":{"id":"byedpi","version":"0.17.3","revision":"7efde1b1296eaaa187b70e951894dde17527489c"},
         "preset":{"id":"custom-ordered","name":"Custom ordered"},
         "parameters":[
           {"flag":"--split","value":{"offsetBytes":3}},
           {"flag":"--split","value":{"offsetBytes":8}}
         ]}
    """

    fun withSchemaVersion(version: Int): String = ORDERED.replace("\"schemaVersion\":1", "\"schemaVersion\":$version")

    fun withRevision(revision: String): String = ORDERED.replace(REVISION, revision)

    fun withVersion(version: String): String = ORDERED.replace("\"0.17.3\"", "\"$version\"")

    fun withUnknownField(): String = ORDERED.replace("\"schemaVersion\":1,", "\"schemaVersion\":1,\"unexpected\":true,")

    const val WRONG_TYPED_OFFSET = """
        {"schemaVersion":1,
         "engine":{"id":"byedpi","version":"0.17.3","revision":"7efde1b1296eaaa187b70e951894dde17527489c"},
         "preset":{"id":"bad-type","name":"Wrong offset type"},
         "parameters":[{"flag":"--split","value":{"offsetBytes":"3"}}]}
    """

    const val OUT_OF_RANGE_OFFSET = """
        {"schemaVersion":1,
         "engine":{"id":"byedpi","version":"0.17.3","revision":"7efde1b1296eaaa187b70e951894dde17527489c"},
         "preset":{"id":"bad-range","name":"Offset out of range"},
         "parameters":[{"flag":"--split","value":{"offsetBytes":16385}}]}
    """

    const val FORBIDDEN_PORT = """
        {"schemaVersion":1,
         "engine":{"id":"byedpi","version":"0.17.3","revision":"7efde1b1296eaaa187b70e951894dde17527489c"},
         "preset":{"id":"bad-port","name":"Bad listener override"},
         "parameters":[{"flag":"--port","value":1080}]}
    """

    const val UNSORTED_SPLITS = """
        {"schemaVersion":1,
         "engine":{"id":"byedpi","version":"0.17.3","revision":"7efde1b1296eaaa187b70e951894dde17527489c"},
         "preset":{"id":"bad-order","name":"Unsorted split"},
         "parameters":[
           {"flag":"--split","value":{"offsetBytes":8}},
           {"flag":"--split","value":{"offsetBytes":3}}
         ]}
    """

    const val UNSORTED_TLS_RECORDS = """
        {"schemaVersion":1,
         "engine":{"id":"byedpi","version":"0.17.3","revision":"7efde1b1296eaaa187b70e951894dde17527489c"},
         "preset":{"id":"bad-tls-order","name":"Unsorted TLS record"},
         "parameters":[
           {"flag":"--tlsrec","value":{"offsetBytes":8}},
           {"flag":"--tlsrec","value":{"offsetBytes":3}}
         ]}
    """
}
