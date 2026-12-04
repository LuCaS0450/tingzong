package cn.musicpilgrimage.app.performance

import android.content.Context
import androidx.work.*
import cn.musicpilgrimage.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal data class AudioDownloadState(val label:String,val progress:Float?=null,val failed:Boolean=false)

/** WorkManager owns the queue, so leaving a wall or losing the process doesn't lose a download. */
class PerformanceAudioDownloadWorker(context:Context,parameters:WorkerParameters):CoroutineWorker(context,parameters) {
    override suspend fun doWork():Result=withContext(Dispatchers.IO) {
        val id=inputData.getString("song")?:return@withContext Result.failure()
        val version=inputData.getInt("version",-1)
        val song=PerformanceCatalog.loadCachedSong(applicationContext,id,version)?:return@withContext Result.failure()
        val store=PerformanceAudioStore(applicationContext)
        val (filename, expected) = song.recording?.downloadFile ?: return@withContext Result.failure()
        val opusTag = opusTag(song)
        if (inputData.getString("opus") != opusTag) return@withContext Result.failure()
        try {
            val base=BuildConfig.SUPABASE_URL.trimEnd('/')+"/storage/v1/object/public/performance-audio/excerpt"
            val part=store.partial(song)
            val job=currentCoroutineContext()
            AudioHttpTransfer.withPartialFile(part) {
                if(store.verifiedDownloadDirectory(song)!=null)return@withPartialFile Result.success()
                check(base.startsWith("https://")){"音乐下载服务尚未配置"}
                val partialBefore=part.length()
                var lastProgress=0L
                AudioHttpTransfer.download(client,"$base/${expected.sha256}.${filename.substringAfterLast('.')}",part,expected) {copied->
                    job.ensureActive()
                    val now=System.currentTimeMillis()
                    if(now-lastProgress>350L){lastProgress=now;setProgressAsync(workDataOf("fraction" to (copied.toFloat()/expected.bytes)))}
                }
                job.ensureActive();store.installDownloaded(song,part)
                android.util.Log.i("PerformanceAudioDownload","Ready ${song.id}; ${expected.bytes} verified bytes; partial-before=$partialBefore")
                Result.success(workDataOf("preparedSong" to song.id,"verifiedBytes" to expected.bytes,"partialBefore" to partialBefore))
            }
        }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
        catch(error:AudioSourceUnavailable){Result.failure(workDataOf("message" to error.message))}
        catch(error:Exception){
            if(runAttemptCount<8)Result.retry()else Result.failure(workDataOf("message" to "音乐准备中断，请重试"))
        }
    }
    companion object {
        internal const val TAG="performance-audio-download"
        internal fun opusTag(song: SongPackage) = song.recording?.opus?.let { "audio-opus:${it.sha256}" }
        private val client get() = PerformanceHttp.client
        internal suspend fun enqueue(context:Context,song:SongPackage,mobileAllowed:Boolean)=withContext(Dispatchers.IO) {
            val manager=WorkManager.getInstance(context)
            val opus = opusTag(song)
            val name="audio:${song.id}:${song.version}" + (opus?.let { ":$it" } ?: "")
            val current=manager.getWorkInfosForUniqueWork(name).get().firstOrNull{!it.state.isFinished}
            if(current!=null&&!mobileAllowed)return@withContext
            val builder=OneTimeWorkRequestBuilder<PerformanceAudioDownloadWorker>()
                .setInputData(workDataOf("song" to song.id,"version" to song.version,"opus" to opus))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(if(mobileAllowed)NetworkType.CONNECTED else NetworkType.UNMETERED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,10,TimeUnit.SECONDS)
                .addTag(TAG).addTag("audio-song:${song.id}").addTag("audio-version:${song.version}")
            if (opus != null) builder.addTag(opus)
            if(current!=null) {
                // Relaxing a Wi-Fi constraint doesn't cancel a transfer or race its partial file.
                manager.updateWork(builder.setId(current.id).build()).get()
            }else manager.enqueueUniqueWork(name,ExistingWorkPolicy.KEEP,builder.build())
        }
    }
}

internal class AudioSourceUnavailable(message:String):IOException(message)

/** Bounded transfer with resumable partial files. A part never becomes a playable file. */
internal object AudioHttpTransfer {
    private val partialFileLocks = ConcurrentHashMap<File, Mutex>()

    suspend fun <T> withPartialFile(part: File, action: () -> T): T =
        partialFileLocks.computeIfAbsent(part) { Mutex() }.withLock(action = action)

    fun valid(file:File,spec:RecordingFile):Boolean = file.isFile&&file.length()==spec.bytes&&
        file.inputStream().buffered().use{stream->
            val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(64*1024)
            while(true){val count=stream.read(buffer);if(count<0)break;digest.update(buffer,0,count)}
            digest.digest().joinToString(""){"%02x".format(it)}==spec.sha256
        }
    fun download(
        client: OkHttpClient,
        url: String,
        part: File,
        spec: RecordingFile,
        onCallReady: (Call) -> Unit = {},
        onProgress: (Long) -> Unit = {},
    ) {
        check(part.parentFile!!.mkdirs()||part.parentFile!!.isDirectory)
        if(part.length()>spec.bytes)part.delete()
        if(valid(part,spec)){onProgress(spec.bytes);return}
        // A complete but damaged file cannot be resumed from EOF.
        if(part.length()==spec.bytes)part.delete()
        val offset=part.length()
        val request=Request.Builder().url(url).header("Accept-Encoding","identity")
            .apply{if(offset>0)header("Range","bytes=$offset-")}.build()
        val call=client.newCall(request)
        onCallReady(call)
        call.execute().use{response->
            if(response.code in listOf(400,404))throw AudioSourceUnavailable("音乐下载源尚未就绪")
            if(response.code in listOf(401,403))throw AudioSourceUnavailable("音乐下载服务暂不可用")
            if(!response.isSuccessful)throw IOException("HTTP ${response.code}")
            val resumed=response.code==206
            if(resumed) {
                val match=Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(response.header("Content-Range").orEmpty())
                    ?:throw IOException("Invalid audio range")
                require(match.groupValues[1].toLong()==offset&&match.groupValues[3].toLong()==spec.bytes){"Audio range does not match"}
            }
            val start=if(resumed)offset else 0L
            val streamDigest=if(start==0L)MessageDigest.getInstance("SHA-256") else null
            RandomAccessFile(part,"rw").use{output->
                if(!resumed)output.setLength(0)
                output.seek(start);var copied=start
                checkNotNull(response.body).byteStream().use{input->
                    val buffer=ByteArray(64*1024)
                    while(true){
                        val count=input.read(buffer);if(count<0)break
                        require(copied+count<=spec.bytes){"Audio exceeds trusted size"}
                        output.write(buffer,0,count)
                        streamDigest?.update(buffer,0,count)
                        copied+=count;onProgress(copied)
                    }
                }
            }
            val verified=if(streamDigest!=null) {
                part.length()==spec.bytes && streamDigest.digest().joinToString(""){"%02x".format(it)}==spec.sha256
            } else {
                valid(part,spec)
            }
            if(!verified) {
                // Retain interrupted prefixes, discard complete corrupt responses.
                if(part.length()>=spec.bytes)part.delete()
                throw IOException("音乐文件校验未通过，正在重新准备")
            }
        }
    }
}
