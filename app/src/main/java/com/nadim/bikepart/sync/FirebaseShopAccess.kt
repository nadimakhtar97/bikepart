package com.nadim.bikepart.sync

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class ShopRole(val wireName: String) {
    Admin("admin"), Owner("owner"), Staff("staff"), PendingApproval("pendingApproval")
}

internal enum class ShopPermission(val wireName: String) {
    EditProducts("editProducts"),
    ReceiveStock("receiveStock"),
    CorrectStock("correctStock"),
    Checkout("checkout"),
    ReadSales("readSales"),
}

internal data class ShopMembership(
    val uid: String,
    val role: ShopRole,
    val permissions: Set<ShopPermission>,
) {
    fun allows(permission: ShopPermission): Boolean =
        role != ShopRole.PendingApproval &&
            (role == ShopRole.Admin || (role == ShopRole.Owner && permission == ShopPermission.Checkout) ||
                permission in permissions)
}

internal class FirebaseSession(
    val uid: String,
    val idToken: String,
    val refreshToken: String,
)

internal class FirebaseShopAccess(private val apiKey: String, private val projectId: String) {
    suspend fun signIn(googleIdToken: String): FirebaseSession {
        require(googleIdToken.isNotBlank())
        val payload = JSONObject()
            .put("postBody", "id_token=${encode(googleIdToken)}&providerId=google.com")
            .put("requestUri", "http://localhost")
            .put("returnSecureToken", true)
        val response = request(
            "https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=${encode(apiKey)}",
            body = payload.toString(),
        ) ?: throw IOException("Firebase sign-in returned no account.")
        return FirebaseSession(
            response.getString("localId"), response.getString("idToken"), response.getString("refreshToken"),
        )
    }

    suspend fun refresh(session: FirebaseSession): FirebaseSession {
        val response = request(
            "https://securetoken.googleapis.com/v1/token?key=${encode(apiKey)}",
            body = "grant_type=refresh_token&refresh_token=${encode(session.refreshToken)}",
            contentType = "application/x-www-form-urlencoded",
        ) ?: throw IOException("Firebase returned no refreshed session.")
        val uid = response.getString("user_id")
        if (uid != session.uid) {
            throw IOException("Firebase refreshed a different account.")
        }
        return FirebaseSession(uid, response.getString("id_token"), response.getString("refresh_token"))
    }

    suspend fun membership(shopId: String, session: FirebaseSession): ShopMembership? {
        val path = listOf(projectId, shopId, session.uid)
        require(path.all { it.isNotBlank() && '/' !in it && it != "." && it != ".." })
        val document = request(
            "https://firestore.googleapis.com/v1/projects/${encode(projectId)}/databases/(default)" +
                "/documents/shops/${encode(shopId)}/members/${encode(session.uid)}",
            token = session.idToken,
        ) ?: return null
        val fields = document.getJSONObject("fields")
        if (!fields.getJSONObject("active").getBoolean("booleanValue")) return null
        val role = when (fields.getJSONObject("role").getString("stringValue")) {
            "admin" -> ShopRole.Admin
            "owner" -> ShopRole.Owner
            "staff" -> ShopRole.Staff
            else -> return null
        }
        val values = fields.getJSONObject("permissions").getJSONObject("arrayValue").optJSONArray("values")
        val granted = buildSet {
            for (index in 0 until (values?.length() ?: 0)) {
                val permission = values!!.getJSONObject(index).getString("stringValue")
                ShopPermission.entries.firstOrNull { it.wireName == permission }?.let { add(it) }
            }
        }
        return ShopMembership(session.uid, role, granted)
    }

    private suspend fun request(
        url: String,
        token: String? = null,
        body: String? = null,
        contentType: String = "application/json",
    ): JSONObject? = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", contentType)
                val bytes = body.toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            when (val status = connection.responseCode) {
                404 -> null
                in 200..299 -> connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
                else -> throw IOException("Firebase request failed (HTTP $status).")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
