package com.nadim.bikepart

import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals

internal object PhoneSetupFixture {
    suspend fun seed(url: String, document: JSONObject) = withContext(Dispatchers.IO) {
        val uri = URI(url)
        require(uri.scheme == "http" && uri.host == "127.0.0.1" && uri.path.startsWith("/v1/projects/demo-"))
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = "PATCH"
            connection.setRequestProperty("Authorization", "Bearer owner")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.doOutput = true
            val fields = JSONObject()
            document.keys().forEach { key -> fields.put(key, firestoreValue(document.get(key))) }
            val body = JSONObject().put("fields", fields).toString().toByteArray(Charsets.UTF_8)
            connection.outputStream.use { it.write(body) }
            assertEquals("Emulator Admin seed failed", 200, connection.responseCode)
        } finally { connection.disconnect() }
    }

    private fun firestoreValue(value: Any): JSONObject = when (value) {
        JSONObject.NULL -> JSONObject().put("nullValue", JSONObject.NULL)
        is String -> JSONObject().put("stringValue", value)
        is Boolean -> JSONObject().put("booleanValue", value)
        is Int, is Long -> JSONObject().put("integerValue", value.toString())
        is Double -> JSONObject().put("doubleValue", value)
        is JSONArray -> JSONObject().put("arrayValue", JSONObject().put("values",
            JSONArray((0 until value.length()).map { firestoreValue(value.get(it)) })))
        is JSONObject -> {
            val fields = JSONObject()
            value.keys().forEach { key -> fields.put(key, firestoreValue(value.get(key))) }
            JSONObject().put("mapValue", JSONObject().put("fields", fields))
        }
        else -> error("Unsupported synthetic Firestore value")
    }
}
