package nl.tader.ssh
import android.content.Context
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.Factory
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.userauth.keyprovider.FileKeyProvider
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.keyprovider.KeyProviderUtil
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.generators.RSAKeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.RSAKeyGenerationParameters
import org.bouncycastle.crypto.util.OpenSSHPrivateKeyUtil
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil
import org.json.JSONObject
import java.math.BigInteger
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom

/** protection: "none" (Keystore seal only), "local" (extra passphrase layer), "openssh" (imported, still passphrase-encrypted). */
data class SshKey(val id:String,val name:String,val type:String,val publicKey:String,val fingerprint:String,val protection:String,val created:Long){
 val needsPassphrase get()=protection!="none"
 fun json()=JSONObject().put("id",id).put("name",name).put("type",type).put("publicKey",publicKey).put("fingerprint",fingerprint).put("protection",protection).put("created",created)
 companion object{fun read(o:JSONObject)=SshKey(o.getString("id"),o.getString("name"),o.getString("type"),o.getString("publicKey"),o.getString("fingerprint"),o.optString("protection","none"),o.optLong("created"))}
}
class SshKeyException(message:String):Exception(message)

/** Private keys live in app-private prefs, sealed by [SecretBox]. Only public material is ever returned in plain form. */
class SshKeyStore(context:Context,private val box:SecretBox=SshCrypto.box(context)) {
 private val prefs=context.getSharedPreferences("ssh-keys",Context.MODE_PRIVATE)
 init{SshCrypto.install()}
 fun keys():List<SshKey> = prefs.all.keys.filter{it.startsWith("meta:")}.mapNotNull{runCatching{SshKey.read(JSONObject(prefs.getString(it,"")!!))}.getOrNull()}.sortedBy{it.name.lowercase()}
 fun key(id:String):SshKey? = prefs.getString("meta:$id",null)?.let{runCatching{SshKey.read(JSONObject(it))}.getOrNull()}
 /** ed25519 by default; "rsa" gives RSA-4096. */
 fun generate(name:String,type:String="ed25519",passphrase:CharArray?=null):SshKey {
  val clean=name.trim().ifEmpty{"pocket-office"}
  val (pem,blob)=if(type=="rsa"){
   val g=RSAKeyPairGenerator();g.init(RSAKeyGenerationParameters(BigInteger.valueOf(65537),SecureRandom(),4096,100));val kp=g.generateKeyPair()
   pem("RSA PRIVATE KEY",OpenSSHPrivateKeyUtil.encodePrivateKey(kp.private)) to OpenSSHPublicKeyUtil.encodePublicKey(kp.public)
  }else{
   val g=Ed25519KeyPairGenerator();g.init(Ed25519KeyGenerationParameters(SecureRandom()));val kp=g.generateKeyPair()
   pem("OPENSSH PRIVATE KEY",OpenSSHPrivateKeyUtil.encodePrivateKey(kp.private)) to OpenSSHPublicKeyUtil.encodePublicKey(kp.public)
  }
  val protect=passphrase?.takeIf{it.isNotEmpty()}
  val secret=if(protect!=null)SshCrypto.lock(pem.toByteArray(),protect).toByteArray() else pem.toByteArray()
  return save(clean,blob,if(protect!=null)"local" else "none",secret)
 }
 /** OpenSSH ("openssh-key-v1"), PKCS#1/PKCS#8 PEM, or PuTTY. An encrypted key needs its passphrase once, to derive the public part; it stays encrypted. */
 fun import(name:String,privateText:String,passphrase:CharArray?=null):SshKey {
  val text=privateText.trim().replace("\r\n","\n")+"\n"
  val provider=parse(text,passphrase)
  val pub=try{provider.public}catch(e:Exception){throw SshKeyException(if(encrypted(text)&&passphrase==null)"Wachtwoordzin vereist" else "Sleutel niet leesbaar: "+(e.message?:e.javaClass.simpleName))}
  try{provider.private}catch(e:Exception){throw SshKeyException(if(encrypted(text))"Onjuiste wachtwoordzin" else "Sleutel niet leesbaar")}
  val blob=Buffer.PlainBuffer().putPublicKey(pub).compactData
  return save(name.trim().ifEmpty{"geïmporteerd"},blob,if(encrypted(text))"openssh" else "none",text.toByteArray())
 }
 private fun save(name:String,blob:ByteArray,protection:String,secret:ByteArray):SshKey {
  val type=Buffer.PlainBuffer(blob).readString()
  val id=java.util.UUID.randomUUID().toString()
  val key=SshKey(id,name,type,"$type ${SshCrypto.b64(blob)} ${comment(name)}",SshCrypto.sha256Fingerprint(blob),protection,System.currentTimeMillis())
  prefs.edit().putString("meta:$id",key.json().toString()).putString("secret:$id",box.seal(secret)).apply();return key
 }
 fun rename(id:String,name:String):SshKey? {val k=key(id)?:return null;val parts=k.publicKey.split(' ');val next=k.copy(name=name.trim().ifEmpty{k.name},publicKey=parts[0]+" "+parts[1]+" "+comment(name.trim().ifEmpty{k.name}));prefs.edit().putString("meta:$id",next.json().toString()).apply();return next}
 /** Returns the hosts that still use the key. Nothing is deleted while in use unless [confirmed]; those hosts then fall back to password auth. */
 fun delete(id:String,hosts:SshHostStore,confirmed:Boolean=false):List<SshHost> {
  val users=hosts.usingKey(id);if(users.isNotEmpty()&&!confirmed)return users
  users.forEach{hosts.save(it.copy(keyId="",auth="password"))}
  prefs.edit().remove("meta:$id").remove("secret:$id").apply();return users
 }
 /** Lazily decrypted provider for sshj; the private key is only unsealed when authentication asks for it. */
 fun provider(id:String,passphrase:()->CharArray?):KeyProvider {
  val meta=key(id)?:throw SshKeyException("Sleutel ontbreekt")
  return object:KeyProvider{
   private var inner:KeyProvider?=null
   private fun load():KeyProvider = inner?:run{
    val sealed=prefs.getString("secret:$id",null)?:throw SshKeyException("Sleutel ontbreekt")
    var plain=box.open(sealed)
    val pass=if(meta.needsPassphrase)passphrase()?:throw SshKeyException("Wachtwoordzin vereist") else null
    if(meta.protection=="local")plain=try{SshCrypto.unlock(String(plain),pass!!)}catch(_:Exception){throw SshKeyException("Onjuiste wachtwoordzin")}
    parse(String(plain),if(meta.protection=="openssh")pass else null).also{inner=it}
   }
   override fun getPrivate():PrivateKey=load().private
   override fun getPublic():PublicKey=load().public
   override fun getType():KeyType=KeyType.fromString(meta.type)
  }
 }
 /** Decrypted private PEM, for tests and the in-app verification only; never written anywhere. */
 internal fun privatePem(id:String,passphrase:CharArray?=null):String{val k=key(id)!!;val plain=box.open(prefs.getString("secret:$id",null)!!);return if(k.protection=="local")String(SshCrypto.unlock(String(plain),passphrase!!)) else String(plain)}
 companion object {
  fun comment(name:String)=name.lowercase().replace(Regex("[^a-z0-9._-]+"),"-").trim('-').ifEmpty{"key"}+"@pocket-office"
  fun encrypted(text:String)=text.contains("ENCRYPTED")||text.contains("Encryption: aes")||isEncryptedV1(text)
  private fun isEncryptedV1(text:String):Boolean = try{
   if(!text.contains("BEGIN OPENSSH PRIVATE KEY"))false else{
    val body=SshCrypto.unb64(text.substringAfter("-----BEGIN OPENSSH PRIVATE KEY-----").substringBefore("-----END").replace(Regex("\\s"),""))
    val b=Buffer.PlainBuffer(body.copyOfRange(15,body.size));b.readString()!="none"
   }}catch(_:Exception){false}
  fun pem(label:String,der:ByteArray)="-----BEGIN $label-----\n"+SshCrypto.b64(der).chunked(70).joinToString("\n")+"\n-----END $label-----\n"
  fun parse(text:String,passphrase:CharArray?):FileKeyProvider {
   val format=KeyProviderUtil.detectKeyFileFormat(text,false)
   val provider=Factory.Named.Util.create(DefaultConfig().fileKeyProviderFactories,format.toString())?:throw SshKeyException("Onbekend sleutelformaat")
   provider.init(text,null,passphrase?.let{p->object:PasswordFinder{override fun reqPassword(r:Resource<*>?)=p.copyOf();override fun shouldRetry(r:Resource<*>?)=false}})
   return provider
  }
 }
}
