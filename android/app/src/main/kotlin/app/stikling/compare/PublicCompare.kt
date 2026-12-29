package app.stikling.compare

import app.stikling.account.AccountConfig
import app.stikling.core.compare.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class PublicLookup(val list:TheirList?=null,val offline:Boolean=false,val code:Int?=null,val covers:Map<String,String> = emptyMap())

/** A GET from the app's fixed public API. Never append a pasted URL, follow redirects, or supply account credentials. */
internal suspend fun publicCompare(address:String):PublicLookup = withContext(Dispatchers.IO){
    if(CompareInput.address("/s/"+address)!=address)return@withContext PublicLookup()
    val connection=URL(AccountConfig.API_BASE.trimEnd('/')+"/s/"+address+"/compare").openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects=false;connection.connectTimeout=10000;connection.readTimeout=10000
        connection.useCaches=false;connection.setRequestProperty("Accept","application/json")
        val code=connection.responseCode
        if(code !in 200..299)PublicLookup(code=code) else {
            val bytes=ByteArrayOutputStream()
            connection.inputStream.use { input -> val b=ByteArray(8192);while(true){
                ensureActive();val n=input.read(b);if(n<0)break;require(bytes.size()+n<=2*1024*1024);bytes.write(b,0,n)
            }}
            val payload=bytes.toString(Charsets.UTF_8.name())
            val root=Json.parseToJsonElement(payload).jsonObject
            val list=readFriendResponse(payload)
            val coverMap=root["coverUrls"] as? JsonObject
            val shown=root["address"]?.jsonPrimitive?.contentOrNull
            val covers=if(shown==null || shown!=address)emptyMap() else list.plants.mapNotNull { p->
                p.coverId?.let { id->coverMap?.get(id)?.jsonPrimitive?.contentOrNull?.let{allowedCover(address,id,it)}?.let{id to it} }
            }.toMap()
            PublicLookup(list,covers=covers)
        }
    }catch(c:CancellationException){throw c}catch(_:IOException){PublicLookup(offline=true)}
    catch(_:IllegalArgumentException){PublicLookup()}finally{connection.disconnect()}
}
internal fun readFriendResponse(json:String):TheirList {
    fun JsonObject.s(k:String)=get(k)?.jsonPrimitive?.contentOrNull
    fun JsonObject.n()=CompareName(requireNotNull(s("name")),s("genus"),s("species"),s("cultivar"))
    val l=Json.parseToJsonElement(json).jsonObject.getValue("list").jsonObject
    val p=l.getValue("plants").jsonArray.map { e->
        val r=e.jsonObject
        TheirPlant(r.n(),CompareSpare.entries.firstOrNull { it.name.equals(r.s("spare"),true) } ?: CompareSpare.None,
            r["spareCount"]?.jsonPrimitive?.intOrNull?:0,r.s("stage"),r.s("type")?.let { it.equals("Propagation",true) || it=="1" }==true,
            (r["cover"] as? JsonObject)?.s("id"))
    }
    return TheirList(l.s("title"),p,l.getValue("wishes").jsonArray.map{it.jsonObject.n()},
        l["wishlistShared"]?.jsonPrimitive?.booleanOrNull?:false,CompareInput.contact(l.s("swapContact")),
        (l["unreadLines"] as? JsonArray).orEmpty().map{it.jsonPrimitive.content})
}
