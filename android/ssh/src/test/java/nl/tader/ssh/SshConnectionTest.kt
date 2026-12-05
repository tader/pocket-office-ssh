package nl.tader.ssh
import android.content.Context
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.util.concurrent.CopyOnWriteArrayList

/** End-to-end against an in-process sshd: TOFU, key auth, PTY shell, resize, install-key exec. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[27])
@ConscryptMode(ConscryptMode.Mode.OFF)
class SshConnectionTest {
 private lateinit var context:Context
 private lateinit var server:SshServer
 private var accepted:PublicKey?=null
 private val execs=CopyOnWriteArrayList<String>()
 private val envs=CopyOnWriteArrayList<Map<String,String>>()
 private val checks=CopyOnWriteArrayList<SshKnownHosts.Check>()
 private var passwordAsked=0
 private val prompts=object:SshPrompts{
  override fun confirmHostKey(host:SshHost,check:SshKnownHosts.Check):Boolean{checks+=check;return true}
  override fun password(host:SshHost):CharArray?{passwordAsked++;return "pw".toCharArray()}
  override fun passphrase(key:SshKey):CharArray?=null
 }
 private inner class Echo(private val exec:String?):Command{
  private lateinit var input:InputStream;private lateinit var output:OutputStream;private var exit:ExitCallback?=null
  override fun setInputStream(i:InputStream){input=i};override fun setOutputStream(o:OutputStream){output=o};override fun setErrorStream(e:OutputStream){};override fun setExitCallback(c:ExitCallback){exit=c}
  override fun start(channel:ChannelSession,env:Environment){
   envs+=HashMap(env.env)
   if(exec!=null){execs+=exec;exit?.onExit(0);return}
   Thread{try{output.write("welkom\r\n".toByteArray());output.flush();val buf=ByteArray(256);while(true){val n=input.read(buf);if(n<0)break;output.write(buf,0,n);output.flush()}}catch(_:Exception){}}.start()
  }
  override fun destroy(channel:ChannelSession){}
 }
 private fun hostKey()=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
 @Before fun setUp(){
  context=RuntimeEnvironment.getApplication();SshCrypto.box={MemoryBox()};SshCrypto.install()
  listOf("ssh-keys","ssh-hosts","ssh-known-hosts").forEach{context.getSharedPreferences(it,0).edit().clear().commit()}
  server=SshServer.setUpDefaultServer().apply{
   port=0;keyPairProvider=KeyPairProvider.wrap(hostKey())
   publickeyAuthenticator=org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator{_,key,_->accepted?.let{KeyUtils.compareKeys(it,key)}==true}
   passwordAuthenticator=org.apache.sshd.server.auth.password.PasswordAuthenticator{_,p,_->p=="pw"}
   shellFactory=org.apache.sshd.server.shell.ShellFactory{Echo(null)}
   commandFactory=org.apache.sshd.server.command.CommandFactory{_,cmd->Echo(cmd)}
   start()
  }
 }
 @After fun tearDown(){server.stop(true)}
 private fun readUntil(c:SshConnection,needle:String):String{val sb=StringBuilder();val buf=ByteArray(256);val end=System.currentTimeMillis()+10_000;while(!sb.contains(needle)&&System.currentTimeMillis()<end){val n=c.input.read(buf);if(n<0)break;sb.append(String(buf,0,n))};return sb.toString()}

 @Test fun tofuKeyAuthShellAndInstall(){
  val keys=SshKeyStore(context);val hosts=SshHostStore(context);val known=SshKnownHosts(context)
  val key=keys.generate("e2e");accepted=keys.provider(key.id){null}.public
  val host=SshHost("t","Test","127.0.0.1",server.port,"me","key",key.id,startup="echo-start");hosts.save(host)
  val c=SshConnection(host,known,keys,hosts,prompts);c.connect(100,30)
  assertEquals(1,checks.size);assertTrue(checks[0] is SshKnownHosts.Check.Unknown);assertEquals(0,passwordAsked)
  assertEquals("100",envs.last()["COLUMNS"]);assertEquals("30",envs.last()["LINES"]);assertEquals("xterm-256color",envs.last()["TERM"])
  assertTrue(readUntil(c,"echo-start").contains("welkom"))
  c.write("ls\r".toByteArray());assertTrue(readUntil(c,"ls").contains("ls"))
  c.resize(120,40);c.close()
  // Second connection: host key is pinned, no prompt.
  val c2=SshConnection(host,known,keys,hosts,prompts);c2.connect(80,24);assertEquals(1,checks.size);c2.close()
  // Install key over password login.
  val other=keys.generate("second");SshConnection.installKey(host,other,known,hosts,prompts)
  assertEquals(1,passwordAsked);assertTrue(execs.single().contains(other.publicKey));assertTrue(execs.single().contains("authorized_keys"))
 }
 @Test fun passwordFallbackAndChangedHostKeyRefused(){
  val keys=SshKeyStore(context);val hosts=SshHostStore(context);val known=SshKnownHosts(context)
  val key=keys.generate("not-accepted");accepted=null
  val host=SshHost("p","P","127.0.0.1",server.port,"me","key+password",key.id);hosts.save(host)
  SshConnection(host,known,keys,hosts,prompts).apply{connect(80,24);close()};assertEquals(1,passwordAsked)
  server.stop(true);val port=server.port
  server=SshServer.setUpDefaultServer().apply{this.port=port;keyPairProvider=KeyPairProvider.wrap(hostKey());passwordAuthenticator=org.apache.sshd.server.auth.password.PasswordAuthenticator{_,_,_->true};shellFactory=org.apache.sshd.server.shell.ShellFactory{Echo(null)};start()}
  try{SshConnection(host,known,keys,hosts,prompts).connect(80,24);fail("changed host key must be refused")}catch(_:Exception){}
  assertTrue(checks.last() is SshKnownHosts.Check.Changed)
 }
}
