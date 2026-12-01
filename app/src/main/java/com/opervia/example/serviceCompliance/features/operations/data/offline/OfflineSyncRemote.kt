package com.opervia.example.serviceCompliance.features.operations.data.offline

import com.google.gson.Gson
import com.opervia.example.serviceCompliance.core.session.UserSession
import com.opervia.example.serviceCompliance.features.operations.data.FieldRepository
import com.opervia.example.serviceCompliance.features.operations.data.OperationsApi
import com.opervia.example.serviceCompliance.features.operations.domain.model.*
import com.opervia.example.serviceCompliance.features.operations.domain.repository.OfflineSyncTransport
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class OfflineAuthenticationRequired : IOException("La sincronización requiere iniciar sesión con la cuenta propietaria.")

/** Cliente delimitado a una cuenta: nunca toma el token de otra sesión para enviar su cola. */
internal class OfflineSyncRemote(baseUrl: String, userId: Long, session: () -> UserSession?) : OfflineSyncTransport {
    init {
        val uri = URI(baseUrl)
        require(uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null && baseUrl.endsWith('/'))
        require(uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("10.0.2.2", "127.0.0.1", "localhost")))
    }
    private val gson = Gson()
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).addInterceptor { chain ->
            val current = session()
            if (current?.userId != userId || current.role != "OPERATOR") throw OfflineAuthenticationRequired()
            chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer ${current.accessToken}").build())
        }.build()
    private val api = Retrofit.Builder().baseUrl(baseUrl).client(client)
        .addConverterFactory(GsonConverterFactory.create(gson)).build().create(OperationsApi::class.java)
    val repository = FieldRepository(api)

    override suspend fun send(batch: OfflineSyncBatch, files: List<OfflineSyncFile>): OfflineSyncResponse = try {
        api.synchronizeBatch(gson.toJson(batch).toRequestBody("application/json".toMediaType()), files.map {
            MultipartBody.Part.createFormData("files", it.fileKey, it.bytes.toRequestBody(it.contentType.toMediaType()))
        })
    } catch (failure: HttpException) {
        if (failure.code() in setOf(401, 403)) throw OfflineAuthenticationRequired()
        throw failure
    }
}
