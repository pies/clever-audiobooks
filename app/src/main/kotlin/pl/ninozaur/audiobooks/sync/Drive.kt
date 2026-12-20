package pl.ninozaur.audiobooks.sync

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.app
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The app's own hidden folder in the listener's Google Drive ("appDataFolder"): only this app can
 * see it, and it can see nothing else in the Drive. Signing in asks for just that.
 */
class Drive(private val token: String) {
  class Unauthorized : IOException("Not signed in")

  data class File(val id: String, val name: String, val modifiedTime: String)

  private fun get(url: String) = Request.Builder().url(url).header("Authorization", "Bearer $token")

  private suspend fun call(req: Request): String = withContext(Dispatchers.IO) {
    http.newCall(req).execute().use { r ->
      if (r.code == 401) throw Unauthorized()
      if (!r.isSuccessful) throw IOException("Google Drive: HTTP ${r.code}")
      r.body.string()
    }
  }

  /** The account's address, to show which one syncs. */
  suspend fun email(): String? =
    runCatching { JSONObject(call(get("$API/about?fields=user/emailAddress").build())).getJSONObject("user").optString("emailAddress").ifEmpty { null } }.getOrNull()

  suspend fun list(): List<File> {
    val o = JSONObject(call(get("$API/files?spaces=appDataFolder&pageSize=200&fields=files(id,name,modifiedTime)").build()))
    val a = o.getJSONArray("files")
    return (0 until a.length()).map { a.getJSONObject(it).let { f -> File(f.getString("id"), f.getString("name"), f.optString("modifiedTime")) } }
  }

  suspend fun read(id: String): String = call(get("$API/files/$id?alt=media").build())

  /** Writes a file: a new one, or [id] replaced. Returns its id. */
  suspend fun write(id: String?, name: String, json: String): String {
    val body = json.toRequestBody(JSON)
    val req = if (id == null) {
      val meta = JSONObject().put("name", name).put("parents", JSONArray().put("appDataFolder")).toString().toRequestBody(JSON)
      val multipart = MultipartBody.Builder().setType("multipart/related".toMediaType()).addPart(meta).addPart(body).build()
      get("$UPLOAD/files?uploadType=multipart&fields=id").post(multipart).build()
    } else {
      get("$UPLOAD/files/$id?uploadType=media&fields=id").patch(body).build()
    }
    return JSONObject(call(req)).getString("id")
  }

  suspend fun delete(id: String) {
    withContext(Dispatchers.IO) {
      http.newCall(get("$API/files/$id").delete().build()).execute().use { r ->
        if (r.code == 401) throw Unauthorized()
        if (!r.isSuccessful && r.code != 404) throw IOException("Google Drive: HTTP ${r.code}")
      }
    }
  }

  companion object {
    private const val API = "https://www.googleapis.com/drive/v3"
    private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
    private val JSON = "application/json; charset=utf-8".toMediaType()
    private val http by lazy { OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build() }

    /** Only the app's own folder: not the listener's files. */
    private val SCOPE = Scope("https://www.googleapis.com/auth/drive.appdata")

    private fun request(email: String?) = AuthorizationRequest.builder()
      .setRequestedScopes(listOf(SCOPE))
      .apply { if (email != null) setAccount(Account(email, "com.google")) }
      .build()

    /** Asks for access; the result may need the listener (choosing an account, agreeing). */
    suspend fun authorize(context: Context, email: String?): AuthorizationResult =
      Identity.getAuthorizationClient(context).authorize(request(email)).await()

    /** A token without asking the listener; null when they need to sign in again. */
    suspend fun token(context: Context, email: String?): String? =
      authorize(context, email).takeIf { !it.hasResolution() }?.accessToken

    /** Forgets a token that stopped working, so the next one is fresh. */
    suspend fun forget(context: Context, token: String) {
      runCatching { Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build()).await() }
    }
  }
}
