package com.example.data.providers

import com.example.data.security.CleartextPolicyInterceptor
import com.example.data.security.RedactingHttpLogger
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object ProviderHttpClientFactory {
    fun create(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(CleartextPolicyInterceptor())
            .addInterceptor(RedactingHttpLogger.createInterceptor())
            .build()
    }
}
