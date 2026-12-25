package org.json

/** Functional mini org.json for local JVM runs (encode/decode roundtrip + fail-closed parse). */
class JSONArray {
    internal val items = mutableListOf<Any?>()

    constructor()

    constructor(source: Collection<*>) { source.forEach { put(it) } }

    constructor(source: Array<*>) { source.forEach { put(it) } }

    constructor(source: String) {
        val parsed = JsonParser(source).parseDocument()
        val arr = parsed as? JSONArray ?: throw JSONException("not an array: $source")
        items.addAll(arr.items)
    }

    fun put(value: Any?): JSONArray { items.add(value ?: JSONObject.NULL); return this }
    fun length(): Int = items.size
    fun getJSONObject(index: Int): JSONObject = items[index] as JSONObject
    fun getString(index: Int): String = when (val v = items.getOrNull(index)) {
        null, JSONObject.NULL -> throw JSONException("no string at $index")
        is String -> v
        else -> v.toString()
    }
    fun optJSONObject(index: Int): JSONObject? = items.getOrNull(index) as? JSONObject
    fun optString(index: Int, fallback: String): String = when (val v = items.getOrNull(index)) {
        null, JSONObject.NULL -> fallback
        is String -> v
        else -> v.toString()
    }
    override fun toString(): String = items.joinToString(",", "[", "]") { ser(it) }
}

class JSONObject {
    companion object {
        val NULL: Any = object : Any() {
            override fun toString(): String = "null"
            override fun equals(other: Any?): Boolean = other === this || other == null
        }
    }

    private val map = LinkedHashMap<String, Any?>()

    constructor()

    constructor(raw: String) {
        val parsed = JsonParser(raw).parseDocument()
        val obj = parsed as? JSONObject ?: throw JSONException("not an object: $raw")
        map.putAll(obj.map)
    }

    /** Like the real org.json: a null value removes the key. */
    fun put(key: String, value: Any?): JSONObject { if (value == null) map.remove(key) else map[key] = value; return this }
    fun getJSONArray(key: String): JSONArray = map[key] as? JSONArray ?: throw JSONException("no array: $key")
    fun optJSONArray(key: String): JSONArray? = map[key] as? JSONArray
    fun getJSONObject(key: String): JSONObject = map[key] as? JSONObject ?: throw JSONException("no object: $key")
    fun optJSONObject(key: String): JSONObject? = map[key] as? JSONObject
    fun getString(key: String): String = when (val v = map[key]) {
        is String -> v
        null -> throw JSONException("no string: $key")
        JSONObject.NULL -> throw JSONException("null string: $key")
        else -> v.toString()
    }
    fun getLong(key: String): Long = when (val v = map[key]) {
        is Number -> v.toLong()
        else -> throw JSONException("no long: $key")
    }
    fun getInt(key: String): Int = when (val v = map[key]) {
        is Number -> v.toInt()
        else -> throw JSONException("no int: $key")
    }
    fun getBoolean(key: String): Boolean = when (val v = map[key]) {
        is Boolean -> v
        else -> throw JSONException("no boolean: $key")
    }
    fun optString(name: String): String = optString(name, "")
    fun optString(name: String, fallback: String): String = when (val v = map[name]) {
        null, JSONObject.NULL -> fallback
        is String -> v
        else -> v.toString()
    }
    fun optInt(name: String): Int = optInt(name, 0)
    fun optInt(name: String, fallback: Int): Int = when (val v = map[name]) {
        is Number -> v.toInt()
        else -> fallback
    }
    fun isNull(name: String): Boolean = map[name] === NULL || (map[name] == null && map.containsKey(name))
    fun has(name: String): Boolean = map.containsKey(name)
    fun opt(name: String): Any? = map[name]?.takeIf { it !== NULL }
    fun optLong(name: String): Long = optLong(name, 0L)
    fun optLong(name: String, fallback: Long): Long = when (val v = map[name]) {
        is Number -> v.toLong()
        else -> fallback
    }
    fun getDouble(name: String): Double = when (val v = map[name]) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull() ?: throw JSONException("no double: $name")
        else -> throw JSONException("no double: $name")
    }
    fun optDouble(name: String): Double = optDouble(name, 0.0)
    fun optDouble(name: String, fallback: Double): Double = when (val v = map[name]) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull() ?: fallback
        else -> fallback
    }
    fun optBoolean(name: String): Boolean = optBoolean(name, false)
    fun optBoolean(name: String, fallback: Boolean): Boolean = when (val v = map[name]) {
        is Boolean -> v
        else -> fallback
    }
    fun keys(): Iterator<String> = map.keys.iterator()
    override fun toString(): String = map.entries.joinToString(",", "{", "}") { (k, v) -> "${ser(k)}:${ser(v)}" }
}

class JSONException(message: String) : RuntimeException(message)

private fun ser(v: Any?): String = when (v) {
    null, JSONObject.NULL -> "null"
    is String -> buildString {
        append('"')
        for (c in v) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }
    is JSONObject, is JSONArray -> v.toString()
    else -> v.toString()
}

private class JsonParser(private val s: String) {
    private var i = 0

    fun parseDocument(): Any? {
        val v = parseValue()
        skipWs()
        if (i != s.length) throw JSONException("trailing at $i")
        return v
    }

    private fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }

    private fun parseValue(): Any? {
        skipWs()
        if (i >= s.length) throw JSONException("eof")
        return when (s[i]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", JSONObject.NULL)
            else -> parseNumber()
        }
    }

    private fun literal(text: String, value: Any?): Any? {
        if (!s.startsWith(text, i)) throw JSONException("bad literal at $i")
        i += text.length
        return value
    }

    private fun parseObject(): JSONObject {
        val obj = JSONObject()
        i++
        skipWs()
        if (i < s.length && s[i] == '}') { i++; return obj }
        while (true) {
            skipWs()
            if (i >= s.length || s[i] != '"') throw JSONException("bad key at $i")
            val key = parseString()
            skipWs()
            if (i >= s.length || s[i] != ':') throw JSONException("bad colon at $i")
            i++
            obj.put(key, parseValue())
            skipWs()
            when (s.getOrNull(i)) {
                ',' -> i++
                '}' -> { i++; return obj }
                else -> throw JSONException("bad object at $i")
            }
        }
    }

    private fun parseArray(): JSONArray {
        val arr = JSONArray()
        i++
        skipWs()
        if (i < s.length && s[i] == ']') { i++; return arr }
        while (true) {
            arr.put(parseValue())
            skipWs()
            when (s.getOrNull(i)) {
                ',' -> i++
                ']' -> { i++; return arr }
                else -> throw JSONException("bad array at $i")
            }
        }
    }

    private fun parseString(): String {
        i++
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) throw JSONException("eof string")
            when (val c = s[i++]) {
                '"' -> return sb.toString()
                '\\' -> {
                    when (val e = s[i++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> throw JSONException("bad escape $e")
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun parseNumber(): Any {
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] in "-+.eE")) i++
        val text = s.substring(start, i)
        if (text.isEmpty()) throw JSONException("bad number at $start")
        // Как настоящий org.json (JSONTokener.nextValue): целое число возвращается как Int, если
        // оно помещается в Int, и только иначе как Long. Раньше стаб всегда давал Long, из-за чего
        // продукт справедливо отвергал собственный сохранённый пресет — «Некорректный тип
        // schemaVersion» — и три теста PresetStore падали, хотя код был цел.
        if (text.any { it in ".eE" }) return text.toDouble()
        val asLong = text.toLong()
        return if (asLong in Int.MIN_VALUE..Int.MAX_VALUE) asLong.toInt() else asLong
    }
}
