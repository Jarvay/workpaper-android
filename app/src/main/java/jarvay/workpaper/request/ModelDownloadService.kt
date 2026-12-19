package jarvay.workpaper.request

import okhttp3.ResponseBody
import retrofit2.http.GET
import retrofit2.http.Streaming
import retrofit2.http.Url

/** 模型文件下载接口，使用独立 Retrofit 实例（不带镜像替换拦截器） */
interface ModelDownloadService {
    @Streaming
    @GET
    suspend fun download(@Url url: String): ResponseBody
}
