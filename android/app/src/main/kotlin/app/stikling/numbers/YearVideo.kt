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
import app.stikling.core.stats.YearVideoShot
import app.stikling.core.stats.yearVideoShots
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val AVC = "video/avc"
private const val FPS = 12
private val flexible = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
private val planar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
private val semiplanar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar

private fun chooseEncoder(width: Int,height: Int): Pair<String,Int>? =
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.asSequence().filter { it.isEncoder && AVC in it.supportedTypes }.mapNotNull { info ->
        runCatching {
            val cap = info.getCapabilitiesForType(AVC)
            if (cap.videoCapabilities?.areSizeAndRateSupported(width,height,FPS.toDouble()) != true) return@runCatching null
            val color = listOf(flexible,planar,semiplanar).firstOrNull { it in cap.colorFormats } ?: return@runCatching null
            info.name to color
        }.getOrNull()
    }.firstOrNull()

private fun videoWidth(spec: YearArtwork): Int? {
    // At 1080 x 1920 the two cards, blend buffer and pixels take 32 MiB before decoding.
    val sizes = if (spec.requirePhotos && Runtime.getRuntime().maxMemory() >= 256L * 1024 * 1024)
        listOf(1080, 576) else listOf(576)
    return sizes.firstOrNull { width ->
        runCatching { chooseEncoder(width, width * spec.format.height / spec.format.width) != null }.getOrDefault(false)
    }
}

internal fun yearVideoAvailable(spec: YearArtwork) = videoWidth(spec) != null

/** Silent local H.264. No network, external encoder or sound. The user's included deck determines the timeline. */
internal suspend fun makeYearVideo(file: File, specs: List<YearArtwork>, media: YearMediaAccess, progress: (Float) -> Unit) {
    require(specs.size>=2 && specs.all { it.format == specs.first().format })
    encodeCards(file, specs, media, yearVideoShots(specs.map { it.card.id }), YEAR_VIDEO_FADE_MILLIS, progress)
}

internal suspend fun encodeCards(
    file: File,
    specs: List<YearArtwork>,
    media: YearMediaAccess,
    frames: List<YearVideoShot>,
    fadeMillis: Long,
    progress: (Float) -> Unit,
) {
    require(specs.size >= 2 && frames.size == specs.size && fadeMillis > 0)
    val w = checkNotNull(videoWidth(specs.first()))
    val h = w * specs.first().format.height / specs.first().format.width
    val (name,color) = checkNotNull(chooseEncoder(w,h))
    val codec = MediaCodec.createByCodecName(name)
    var muxer: MediaMuxer? = null
    var started = false
    var track = -1
    var codecStarted = false
    val info = MediaCodec.BufferInfo()
    var ended = false
    val total = frames.last().startMillis + frames.last().holdMillis
    val count = (total*FPS/1000).toInt()
    val mix = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    var current: Bitmap? = null
    var previous: Bitmap? = null
    val pixels = IntArray(w*h)
    // Only for an encoder that gives no picture to draw in and takes tightly packed bytes.
    val raw by lazy { ByteArray(w*h*3/2) }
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
            setInteger(MediaFormat.KEY_COLOR_FORMAT,color);setInteger(MediaFormat.KEY_BIT_RATE, if (w == 1080) 8_000_000 else 3_000_000)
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
            val alpha=(elapsed*255/fadeMillis).toInt().coerceIn(0,255)
            if (bg!=null && alpha<255) {
                paint.alpha=255;canvas.drawBitmap(bg,0f,0f,paint)
                paint.alpha=alpha;canvas.drawBitmap(checkNotNull(current),0f,0f,paint)
                mix.getPixels(pixels,0,w,0,0,w,h)
            } else {
                checkNotNull(current).getPixels(pixels,0,w,0,0,w,h)
            }
            val slot=input()
            // Read first: asking for the buffer after the picture would make the picture unusable.
            val capacity=checkNotNull(codec.getInputBuffer(slot)).capacity()
            val image=codec.getInputImage(slot)
            val size=if (image!=null) {
                // The encoder says where each row and sample goes. A hardware encoder often pads its rows.
                val (y,u,v)=image.planes.map { YuvPlane(it.buffer,it.rowStride,it.pixelStride) }
                yearYuvPlanes(pixels,w,h,y,u,v)
                capacity
            } else {
                check(color!=flexible) { "Video encoder gave no picture to draw in." }
                yearYuv420(pixels,w,h,color==planar,raw)
                val buffer=checkNotNull(codec.getInputBuffer(slot));buffer.clear()
                check(buffer.remaining()>=raw.size);buffer.put(raw)
                raw.size
            }
            codec.queueInputBuffer(slot,0,size,frame*1_000_000L/FPS,0)
            progress((frame+1f)/count)
        }
        codec.queueInputBuffer(input(),0,0,count*1_000_000L/FPS,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        repeat(1000) {
            currentCoroutineContext().ensureActive();drain()
            if (ended) {
                // Stopped here, so a file that couldn't be finished is reported.
                checkNotNull(muxer).stop();started=false
                return
            }
            kotlinx.coroutines.delay(10)
        }
        error("Video encoder output timed out.")
    } finally {
        previous?.recycle();current?.recycle();mix.recycle()
        closeInTurn({ if (codecStarted) codec.stop() }, { codec.release() },
            { if (started) muxer?.stop() }, { muxer?.release() })
    }
}

/** Every step runs, also when one before it throws, and none of them takes the place of what is already
 * being thrown, such as a cancel. */
internal fun closeInTurn(vararg steps: () -> Unit) { steps.forEach { runCatching(it) } }

/** One plane of an encoder's input picture, laid out from the buffer's position as the encoder wants it. */
internal class YuvPlane(private val buffer: ByteBuffer, private val rowStride: Int, private val pixelStride: Int) {
    private val start = buffer.position()
    fun put(x: Int, y: Int, value: Int) { buffer.put(start+y*rowStride+x*pixelStride,value.coerceIn(0,255).toByte()) }
}

/** BT.601 limited-range YUV; one chroma sample per 2x2 square. */
internal fun yearYuvPlanes(rgb: IntArray,w: Int,h: Int,luma: YuvPlane,blue: YuvPlane,red: YuvPlane) {
    for (y in 0 until h) for (x in 0 until w) {
        val p=rgb[y*w+x]
        val r=(p shr 16) and 255;val g=(p shr 8) and 255;val b=p and 255
        luma.put(x,y,((66*r+129*g+25*b+128) shr 8)+16)
        if (x%2==0 && y%2==0) {
            blue.put(x/2,y/2,((-38*r-74*g+112*b+128) shr 8)+128)
            red.put(x/2,y/2,((112*r-94*g-18*b+128) shr 8)+128)
        }
    }
}

/** The same picture as tightly packed bytes, UV interleaved or planar. */
internal fun yearYuv420(rgb: IntArray,w: Int,h: Int,planar: Boolean,out: ByteArray) {
    val ySize=w*h;val uvSize=ySize/4
    fun plane(from: Int,rowStride: Int,pixelStride: Int) =
        YuvPlane(ByteBuffer.wrap(out,from,out.size-from),rowStride,pixelStride)
    yearYuvPlanes(rgb,w,h,plane(0,w,1),
        if (planar) plane(ySize,w/2,1) else plane(ySize,w,2),
        if (planar) plane(ySize+uvSize,w/2,1) else plane(ySize+1,w,2))
}
