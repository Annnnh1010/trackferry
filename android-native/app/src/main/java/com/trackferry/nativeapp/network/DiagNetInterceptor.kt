package com.trackferry.nativeapp.network

import com.trackferry.nativeapp.core.DiagLog
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** 把失败和很慢的请求记进诊断日志。只记方法和路径，不记地址参数和内容。 */
object DiagNetInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val what = "${req.method} ${req.url.encodedPath}"
        val start = System.nanoTime()
        val resp = try {
            chain.proceed(req)
        } catch (e: IOException) {
            DiagLog.w("网络", "$what 失败：${e.javaClass.simpleName} ${e.message.orEmpty()}")
            throw e
        }
        val ms = (System.nanoTime() - start) / 1_000_000
        when {
            resp.code >= 400 -> DiagLog.w("网络", "$what → ${resp.code}（${ms} ms）")
            ms > 3000 -> DiagLog.i("网络", "$what 慢：${ms} ms")
        }
        return resp
    }
}
