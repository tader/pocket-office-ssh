package nl.tader.ssh
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** auth: "key", "password" or "key+password" (key first, password as fallback). */
data class SshHost(val id:String,val name:String,val host:String,val port:Int=22,val user:String,val auth:String="key",val keyId:String="",val startup:String="",val lastUsed:Long=0,val hasPassword:Boolean=false,val scheme:String="",val fontSize:Int=0){
 /** [scheme]: colour scheme id, "" follows the global default. [fontSize]: terminal size in sp, 0 follows the global default. */
 val target get()="$user@$host"+(if(port!=22)":$port" else "")
 val label get()=name.ifBlank{target}
 fun usesKey()=auth=="key"||auth=="key+password"
 fun usesPassword()=auth=="password"||auth=="key+password"
 fun json()=JSONObject().put("id",id).put("name",name).put("host",host).put("port",port).put("user",user).put("auth",auth).put("keyId",keyId).put("startup",startup).put("lastUsed",lastUsed).put("hasPassword",hasPassword).put("scheme",scheme).put("fontSize",fontSize)
 companion object{
  fun read(o:JSONObject):SshHost?=try{SshHost(o.getString("id"),o.optString("name"),o.getString("host"),o.optInt("port",22),o.getString("user"),o.optString("auth","key").takeIf{it in AUTHS}?:"key",o.optString("keyId"),o.optString("startup"),o.optLong("lastUsed"),o.optBoolean("hasPassword"),o.optString("scheme"),o.optInt("fontSize")).takeIf{it.host.isNotBlank()&&it.user.isNotBlank()&&it.port in 1..65535}}catch(_:Exception){null}
  val AUTHS=listOf("key","password","key+password")
  fun newId()=java.util.UUID.randomUUID().toString().substring(0,8)
 }
}

class SshHostStore(context:Context,private val box:SecretBox=SshCrypto.box(context)) {
 private val prefs=context.getSharedPreferences("ssh-hosts",Context.MODE_PRIVATE)
 fun hosts():List<SshHost> = try{val a=JSONArray(prefs.getString("hosts","[]"));(0 until a.length()).mapNotNull{SshHost.read(a.getJSONObject(it))}}catch(_:Exception){emptyList()}
 fun host(id:String)=hosts().firstOrNull{it.id==id}
 /** Most recently used first, then by name. */
 fun ordered()=hosts().sortedWith(compareByDescending<SshHost>{it.lastUsed}.thenBy{it.label.lowercase()})
 fun save(host:SshHost){val next=host.copy(hasPassword=prefs.contains("pw:${host.id}"));val all=hosts();write(if(all.any{it.id==host.id})all.map{if(it.id==host.id)next else it}else all+next)}
 fun remove(id:String){write(hosts().filter{it.id!=id});prefs.edit().remove("pw:$id").apply()}
 fun touch(id:String,now:Long=System.currentTimeMillis()){host(id)?.let{save(it.copy(lastUsed=now))}}
 fun usingKey(keyId:String)=hosts().filter{it.keyId==keyId&&it.usesKey()}
 /** Remembered passwords are sealed like private keys; passing null forgets it. */
 fun setPassword(id:String,password:CharArray?){
  val e=prefs.edit();if(password==null||password.isEmpty())e.remove("pw:$id")else e.putString("pw:$id",box.seal(String(password).toByteArray()));e.apply()
  host(id)?.let{save(it)}
 }
 /** Global default terminal font size (sp); 0 = [SshFontSize.DEFAULT]. */
 fun defaultFontSize()=SshFontSize.clamp(prefs.getInt("font-default",SshFontSize.DEFAULT))
 fun setDefaultFontSize(sp:Int){prefs.edit().putInt("font-default",SshFontSize.clamp(sp)).apply()}
 fun password(id:String):CharArray?=prefs.getString("pw:$id",null)?.let{runCatching{String(box.open(it)).toCharArray()}.getOrNull()}
 private fun write(list:List<SshHost>){prefs.edit().putString("hosts",JSONArray(list.map{it.json()}).toString()).apply()}
}

/** Trust on first use: an unknown host key is confirmed once by fingerprint, then pinned; a changed key is refused. */
class SshKnownHosts(context:Context) {
 private val prefs=context.getSharedPreferences("ssh-known-hosts",Context.MODE_PRIVATE)
 sealed class Check{object Trusted:Check();data class Unknown(val fingerprint:String):Check();data class Changed(val fingerprint:String,val previous:String):Check()}
 fun name(host:String,port:Int)=if(port==22)host else "[$host]:$port"
 fun check(host:String,port:Int,type:String,blob:ByteArray):Check {
  val known=prefs.getString(name(host,port),null)?:return Check.Unknown(SshCrypto.sha256Fingerprint(blob))
  val entry="$type ${SshCrypto.b64(blob)}"
  return if(known==entry)Check.Trusted else Check.Changed(SshCrypto.sha256Fingerprint(blob),runCatching{SshCrypto.sha256Fingerprint(SshCrypto.unb64(known.substringAfter(' ')))}.getOrDefault("?"))
 }
 fun trust(host:String,port:Int,type:String,blob:ByteArray){prefs.edit().putString(name(host,port),"$type ${SshCrypto.b64(blob)}").apply()}
 fun algorithms(host:String,port:Int):List<String> = listOfNotNull(prefs.getString(name(host,port),null)?.substringBefore(' '))
 fun forget(host:String,port:Int){prefs.edit().remove(name(host,port)).apply()}
}
