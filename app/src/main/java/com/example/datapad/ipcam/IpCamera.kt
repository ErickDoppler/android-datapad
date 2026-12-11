package com.example.datapad.ipcam

import org.json.JSONArray
import org.json.JSONObject

/**
 * A network camera. Only Hikvision's snapshot interface is spoken for now: one still JPEG per request,
 * polled, from `/ISAPI/Streaming/channels/<channel>01/picture`. The password is not here: it is kept
 * encrypted by the keystore, under [key].
 */
data class IpCamera(val name: String, val host: String, val port: Int = 80, val user: String = "admin", val channel: Int = 1) {

    /** The path of the snapshot: channel 1 main stream is 101, channel 2 is 201. */
    val path: String get() = "/ISAPI/Streaming/channels/${channel}01/picture"

    /** What the password is filed under. */
    val key: String get() = "ipcam:${host.lowercase()}:$port"

    fun toJson(): JSONObject = JSONObject().put("name", name).put("host", host).put("port", port).put("user", user).put("channel", channel)

    companion object {
        fun fromJson(o: JSONObject): IpCamera? {
            val host = o.optString("host").trim()
            if (host.isEmpty()) return null
            return IpCamera(
                o.optString("name").ifBlank { host }.take(24), host, o.optInt("port", 80).coerceIn(1, 65535),
                o.optString("user", "admin"), o.optInt("channel", 1).coerceIn(1, 64),
            )
        }

        fun listFrom(a: JSONArray?): List<IpCamera> {
            if (a == null) return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }
        }

        fun listToJson(l: List<IpCamera>): JSONArray = JSONArray().also { a -> l.forEach { a.put(it.toJson()) } }
    }
}
