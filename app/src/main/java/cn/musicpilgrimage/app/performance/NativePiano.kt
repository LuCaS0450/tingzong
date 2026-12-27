package cn.musicpilgrimage.app.performance

import java.io.Closeable

/** All control calls come from one serialized thread; resource loading happens before start. */
internal class NativePiano:Closeable {
    companion object { init { System.loadLibrary("tingzong_piano") } }
    val handle:Long=create().also{check(it!=0L){"这台设备暂时无法打开钢琴音频"}}
    private var closed=false
    external fun create():Long
    external fun destroy(handle:Long)
    external fun setBacking(handle:Long,sampleRate:Int,speed:Double,stereoPcm:FloatArray):Boolean
    external fun setOpusBacking(handle:Long,filePath:String,speed:Double,expectedFrames:Int):Boolean
    external fun start(handle:Long,start:Double,end:Double,speed:Double,bpm:Double,beats:Int):Boolean
    external fun pause(handle:Long)
    external fun position(handle:Long):Long
    external fun counting(handle:Long):Int
    external fun isPlaying(handle:Long):Boolean
    external fun failed(handle:Long):Boolean
    external fun sampleRate(handle:Long):Int
    external fun setMuted(handle:Long,muted:Boolean)
    /** Peak of the last buffer actually handed to the output stream, for audio diagnostics. */
    external fun outputPeak(handle:Long):Float
    override fun close(){if(!closed){closed=true;destroy(handle)}}
}
