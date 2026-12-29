package app.stikling.compare

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.compare.CompareInput
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.guid
import app.stikling.rememberPhotoCache
import java.net.HttpURLConnection
import java.net.URI
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*

internal fun allowedCover(address:String,id:String,value:String):String? {
    val parsed=try{URI(value)}catch(_:Exception){return null}
    if(guid(id)==null || CompareInput.address("/s/"+address)!=address || !parsed.scheme.equals("https",true) ||
        !parsed.host.equals("share.stikling.app",true) || parsed.port !in setOf(-1,443) || parsed.rawUserInfo!=null ||
        parsed.rawQuery!=null || parsed.rawFragment!=null)return null
    return value.takeIf{parsed.rawPath in listOf("/"+address+"/photos/"+id+"/thumb","/"+address+"/photos/"+id+"/full")}
}
private val imageIo=Dispatchers.IO.limitedParallelism(2)
private suspend fun publicThumb(url:String):ImageBitmap?=withContext(imageIo){
    val c=URI(url).toURL().openConnection() as HttpURLConnection
    try {
        c.instanceFollowRedirects=false;c.connectTimeout=5000;c.readTimeout=5000;c.useCaches=false
        if(c.responseCode!=200)return@withContext null
        val bytes=ByteArrayOutputStream()
        c.inputStream.use{input->val buf=ByteArray(8192);while(true){ensureActive();val n=input.read(buf);if(n<0)break
            if(bytes.size()+n>2097152)return@withContext null;bytes.write(buf,0,n)}}
        val data=bytes.toByteArray()
        val bounds=BitmapFactory.Options().also{it.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.size,it)}
        if(bounds.outWidth !in 1..16000 || bounds.outHeight !in 1..16000)return@withContext null
        val opts=BitmapFactory.Options();opts.inSampleSize=1
        while(maxOf(bounds.outWidth,bounds.outHeight)/opts.inSampleSize>192)opts.inSampleSize*=2
        BitmapFactory.decodeByteArray(data,0,data.size,opts)?.asImageBitmap()
    }finally{c.disconnect()}
}

/** Decorative only. A missing photo must not hide a match or make a list unusable offline. */
@Composable internal fun CompareCover(space:RecordSpace,id:String?,publicUrl:String?,local:Boolean,batch:Boolean){
    val app=LocalContext.current.applicationContext as StiklingApplication
    val cache=rememberPhotoCache()
    val image by produceState<ImageBitmap?>(null,space,id,publicUrl,local){
        value=null
        try{
            value=when{local && id!=null->cache.decodeMedia(app.media,space,id,PhotoSize.Thumbnail,144)
                ?:cache.decodeMedia(app.media,space,id,PhotoSize.Full,144)
                publicUrl!=null->publicThumb(publicUrl)
                else->null}
        }catch(e:CancellationException){throw e}catch(_:Exception){value=null}
    }
    val photo=image
    if(photo!=null)Image(photo,null,Modifier.size(48.dp),contentScale=ContentScale.Crop)
    else Icon(painterResource(if(batch)R.drawable.ic_propagate else R.drawable.ic_plants),null,Modifier.size(36.dp))
}
