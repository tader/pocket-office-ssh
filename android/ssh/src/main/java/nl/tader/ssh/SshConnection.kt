package nl.tader.ssh
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.method.AuthMethod
import net.schmizz.sshj.userauth.method.AuthPassword
import net.schmizz.sshj.userauth.method.AuthPublickey
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import java.io.InputStream
import java.io.OutputStream
import java.security.PublicKey
import java.util.concurrent.TimeUnit

/** Blocking callbacks invoked from the connection thread; implementations show a dialog and wait. */
interface SshPrompts {
 /** Unknown key: confirm the fingerprint once (TOFU). Changed key: show a warning and refuse. */
 fun confirmHostKey(host:SshHost,check:SshKnownHosts.Check):Boolean
 fun password(host:SshHost):CharArray?
 /** The implementation stores it in [SshSessionSecrets] when the user ticks "remember for this session". */
 fun passphrase(key:SshKey):CharArray?
}

/** One interactive shell over sshj. All methods except [write]/[resize] block and must run off the main thread. */
class SshConnection(private val host:SshHost,private val known:SshKnownHosts,private val keys:SshKeyStore,private val hosts:SshHostStore,private val prompts:SshPrompts) {
 private val client=SSHClient(DefaultConfig())
 private var session:Session?=null
 private var shell:Session.Shell?=null
 val input:InputStream get()=shell!!.inputStream
 private val output:OutputStream get()=shell!!.outputStream
 @Volatile var closed=false;private set
 init{SshCrypto.install()}

 fun connect(cols:Int,rows:Int) {
  open(client,host,known,prompts)
  client.connection.keepAlive.keepAliveInterval=30
  client.auth(host.user,authMethods(host,keys,hosts,prompts))
  val s=client.startSession();session=s
  s.allocatePTY("xterm-256color",cols.coerceAtLeast(20),rows.coerceAtLeast(5),0,0,emptyMap())
  shell=s.startShell()
  if(host.startup.isNotBlank())write((host.startup.trimEnd()+"\r").toByteArray())
 }
 @Synchronized fun write(bytes:ByteArray){if(closed)return;try{output.write(bytes);output.flush()}catch(_:Exception){}}
 fun resize(cols:Int,rows:Int){try{shell?.changeWindowDimensions(cols,rows,0,0)}catch(_:Exception){}}
 fun close(){closed=true;try{session?.close()}catch(_:Exception){};try{client.disconnect()}catch(_:Exception){}}

 companion object {
  internal fun open(client:SSHClient,host:SshHost,known:SshKnownHosts,prompts:SshPrompts){
   client.addHostKeyVerifier(TofuVerifier(host,known,prompts))
   client.connectTimeout=15_000;client.timeout=0
   client.connect(host.host,host.port)
  }
  internal fun authMethods(host:SshHost,keys:SshKeyStore,hosts:SshHostStore,prompts:SshPrompts):List<AuthMethod> {
   val methods=mutableListOf<AuthMethod>()
   if(host.usesKey()&&host.keyId.isNotBlank())keys.key(host.keyId)?.let{key->methods+=AuthPublickey(keys.provider(key.id){SshSessionSecrets.passphrase(key.id)?:prompts.passphrase(key)})}
   if(host.usesPassword()||methods.isEmpty())methods+=AuthPassword(object:PasswordFinder{
    var tries=0
    override fun reqPassword(r:Resource<*>?):CharArray?{tries++;return (if(tries==1)hosts.password(host.id) else null)?:prompts.password(host)}
    override fun shouldRetry(r:Resource<*>?)=tries<3
   })
   return methods
  }
  /** Appends the public key to ~/.ssh/authorized_keys after a one-off password login. */
  fun installKey(host:SshHost,key:SshKey,known:SshKnownHosts,hosts:SshHostStore,prompts:SshPrompts) {
   SshCrypto.install()
   val client=SSHClient(DefaultConfig())
   try{
    open(client,host,known,prompts)
    val pw=hosts.password(host.id)?:prompts.password(host)?:throw SshKeyException("Geen wachtwoord")
    client.authPassword(host.user,pw)
    val line=key.publicKey.replace("'","")
    client.startSession().use{s->
     val cmd=s.exec("umask 077; mkdir -p ~/.ssh && touch ~/.ssh/authorized_keys && (grep -qxF '$line' ~/.ssh/authorized_keys || printf '%s\\n' '$line' >> ~/.ssh/authorized_keys)")
     cmd.join(20,TimeUnit.SECONDS)
     val status=cmd.exitStatus;if(status==null||status!=0)throw SshKeyException("Installeren mislukt ("+(status?:"geen status")+")")
    }
   }finally{try{client.disconnect()}catch(_:Exception){}}
  }
 }
}

/** Session-only passphrase cache ("remember for this session"); cleared when the app process ends. */
object SshSessionSecrets {
 private val passphrases=mutableMapOf<String,CharArray>()
 @Synchronized fun passphrase(id:String)=passphrases[id]?.copyOf()
 @Synchronized fun remember(id:String,p:CharArray){passphrases[id]=p.copyOf()}
 @Synchronized fun forget(id:String){passphrases.remove(id)?.fill(' ')}
}

internal class TofuVerifier(private val host:SshHost,private val known:SshKnownHosts,private val prompts:SshPrompts):HostKeyVerifier {
 override fun verify(hostname:String,port:Int,key:PublicKey):Boolean {
  val blob=Buffer.PlainBuffer().putPublicKey(key).compactData;val type=Buffer.PlainBuffer(blob).readString()
  return when(val check=known.check(hostname,port,type,blob)){
   SshKnownHosts.Check.Trusted->true
   is SshKnownHosts.Check.Unknown->prompts.confirmHostKey(host,check).also{if(it)known.trust(hostname,port,type,blob)}
   is SshKnownHosts.Check.Changed->{prompts.confirmHostKey(host,check);false}
  }
 }
 /** Empty: let sshj negotiate normally (pinning "ssh-rsa" would block rsa-sha2-* on modern servers). */
 override fun findExistingAlgorithms(hostname:String,port:Int):List<String> = emptyList()
}
