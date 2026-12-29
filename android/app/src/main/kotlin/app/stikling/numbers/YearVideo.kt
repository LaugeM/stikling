package app.stikling.numbers

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import app.stikling.core.stats.YEAR_VIDEO_FADE_MILLIS
import app.stikling.core.stats.yearVideoShots
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val AVC = "video/avc"
private const val FPS = 12
private val planar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
private val semiplanar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar

private fun chooseEncoder(width: Int,height: Int): Pair<String,Int>? =
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.asSequence().filter { it.isEncoder && AVC in it.supportedTypes }.mapNotNull { info ->
        runCatching {
            val cap = info.getCapabilitiesForType(AVC)
            if (cap.videoCapabilities?.areSizeAndRateSupported(width,height,FPS.toDouble()) != true) return@runCatching null
            val color = listOf(planar,semiplanar).firstOrNull { it in cap.colorFormats } ?: return@runCatching null
            info.name to color
        }.getOrNull()
    }.firstOrNull()

internal fun yearVideoAvailable(spec: YearArtwork): Boolean {
    val width = 576
    return runCatching { chooseEncoder(width,width*spec.format.height/spec.format.width) != null }.getOrDefault(false)
}

/** Silent local H.264. No network, external encoder or sound. The user's included deck determines the timeline. */
internal suspend fun makeYearVideo(file: File, specs: List<YearArtwork>, media: YearMediaAccess, progress: (Float) -> Unit) {
    require(specs.size>=2 && specs.all { it.format == specs.first().format })
    val w = 576; val h = w*specs.first().format.height/specs.first().format.width
    val (name,color) = checkNotNull(chooseEncoder(w,h))
    val codec = MediaCodec.createByCodecName(name)
    var muxer: MediaMuxer? = null
    var started = false
    var track = -1
    var codecStarted = false
    val info = MediaCodec.BufferInfo()
    var ended = false
    val frames = yearVideoShots(specs.map { it.card.id })
    val total = frames.last().startMillis + frames.last().holdMillis
    val count = (total*FPS/1000).toInt()
    val mix = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    var current: Bitmap? = null
    var previous: Bitmap? = null
    val pixels = IntArray(w*h)
    val raw = ByteArray(w*h*3/2)
    fun drain() {
        while (true) {
            when (val out = codec.dequeueOutputBuffer(info, 0)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(!started)
                    track = checkNotNull(muxer).addTrack(codec.outputFormat)
                    checkNotNull(muxer).start();started=true
                }
                else -> if (out>=0) {
                    try {
                        if (info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                            check(started)
                            val buffer=checkNotNull(codec.getOutputBuffer(out));buffer.position(info.offset);buffer.limit(info.offset+info.size)
                            checkNotNull(muxer).writeSampleData(track,buffer,info)
                        }
                        ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally { codec.releaseOutputBuffer(out,false) }
                }
            }
        }
    }
    suspend fun input(): Int {
        repeat(1000) {
            currentCoroutineContext().ensureActive()
            drain()
            val index=codec.dequeueInputBuffer(10000)
            if (index>=0) return index
        }
        error("Video encoder input timed out.")
    }
    try {
        val format = MediaFormat.createVideoFormat(AVC,w,h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,color);setInteger(MediaFormat.KEY_BIT_RATE,3_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE,FPS);setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        }
        codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        muxer=MediaMuxer(file.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        codec.start();codecStarted=true
        var index=-1
        val canvas=Canvas(mix);val paint=Paint(Paint.FILTER_BITMAP_FLAG)
        for (frame in 0 until count) {
            currentCoroutineContext().ensureActive();media.checkOwner()
            val at=frame*1000L/FPS
            val next=frames.indexOfLast { it.startMillis <= at }
            if (next != index) {
                previous?.recycle();previous=current
                current=drawYearArtwork(specs[next],w,media::photo).bitmap;index=next
            }
            val bg=previous
            val elapsed=at-frames[index].startMillis
            val alpha=(elapsed*255/YEAR_VIDEO_FADE_MILLIS).toInt().coerceIn(0,255)
            if (bg!=null && alpha<255) {
                paint.alpha=255;canvas.drawBitmap(bg,0f,0f,paint)
                paint.alpha=alpha;canvas.drawBitmap(checkNotNull(current),0f,0f,paint)
                mix.getPixels(pixels,0,w,0,0,w,h)
            } else {
                checkNotNull(current).getPixels(pixels,0,w,0,0,w,h)
            }
            yearYuv420(pixels,w,h,color==planar,raw)
            val slot=input();val buffer=checkNotNull(codec.getInputBuffer(slot));buffer.clear()
            check(buffer.remaining()>=raw.size);buffer.put(raw)
            codec.queueInputBuffer(slot,0,raw.size,frame*1_000_000L/FPS,0)
            progress((frame+1f)/count)
        }
        codec.queueInputBuffer(input(),0,0,count*1_000_000L/FPS,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        repeat(1000) {
            currentCoroutineContext().ensureActive();drain()
            if (ended) return
            kotlinx.coroutines.delay(10)
        }
        error("Video encoder output timed out.")
    } finally {
        previous?.recycle();current?.recycle();mix.recycle()
        try { if (codecStarted) codec.stop() } finally { codec.release() }
        try { if (started) muxer?.stop() } finally { muxer?.release() }
    }
}

/** BT.601 limited-range YUV; one chroma sample per 2x2 square, UV or planar. */
internal fun yearYuv420(rgb: IntArray,w: Int,h: Int,planar: Boolean,out: ByteArray) {
    val ySize=w*h;val uvSize=ySize/4
    for (y in 0 until h) for (x in 0 until w) {
        val i=y*w+x;val p=rgb[i]
        val r=(p shr 16) and 255;val g=(p shr 8) and 255;val b=p and 255
        out[i]=(((66*r+129*g+25*b+128) shr 8)+16).coerceIn(0,255).toByte()
        if (x%2==0 && y%2==0) {
            val u=(((-38*r-74*g+112*b+128) shr 8)+128).coerceIn(0,255).toByte()
            val v=(((112*r-94*g-18*b+128) shr 8)+128).coerceIn(0,255).toByte()
            val j=y/2*(w/2)+x/2
            if (planar) { out[ySize+j]=u;out[ySize+uvSize+j]=v }
            else { out[ySize+2*j]=u;out[ySize+2*j+1]=v }
        }
    }
}
