package nl.tader.ssh
import android.content.Context
import org.robolectric.RuntimeEnvironment
import nl.tader.toolkit.DockItem
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[27])
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
class SshStoreTest {
 private lateinit var context:Context
 private val box=MemoryBox()
 @Before fun setUp(){context=RuntimeEnvironment.getApplication();SshCrypto.box={box};listOf("ssh-keys","ssh-hosts","ssh-known-hosts").forEach{context.getSharedPreferences(it,0).edit().clear().commit()}}

 private fun publicFromPrivate(pem:String,pass:CharArray?=null):String{val p=SshKeyStore.parse(pem,pass);val blob=net.schmizz.sshj.common.Buffer.PlainBuffer().putPublicKey(p.public).compactData;return net.schmizz.sshj.common.Buffer.PlainBuffer(blob).readString()+" "+SshCrypto.b64(blob)}
 private fun sshKeygen(pem:String,pass:String=""):String?{
  val bin=listOf("/usr/bin/ssh-keygen","/opt/homebrew/bin/ssh-keygen","/usr/local/bin/ssh-keygen").firstOrNull{File(it).canExecute()}?:return null
  val f=File.createTempFile("sshkey",".key");f.writeText(pem);f.setReadable(false,false);f.setReadable(true,true)
  return try{val p=ProcessBuilder(bin,"-y","-P",pass,"-f",f.path).redirectErrorStream(true).start();val out=p.inputStream.bufferedReader().readText().trim();assertEquals("ssh-keygen: $out",0,p.waitFor());out.split(' ').take(2).joinToString(" ")}finally{f.delete()}
 }

 @Test fun ed25519GenerateSealReloadMatchesSshKeygen(){
  val store=SshKeyStore(context)
  val key=store.generate("Laptop thuis")
  assertEquals("ssh-ed25519",key.type);assertTrue(key.publicKey.startsWith("ssh-ed25519 AAAA"));assertTrue(key.publicKey.endsWith(" laptop-thuis@pocket-office"))
  assertTrue(key.fingerprint.startsWith("SHA256:"))
  val raw=context.getSharedPreferences("ssh-keys",0).getString("secret:${key.id}",null)!!
  assertFalse("private key must be sealed",raw.contains("PRIVATE KEY"))
  val reloaded=SshKeyStore(context).key(key.id)!!;assertEquals(key,reloaded)
  val pem=store.privatePem(key.id)
  assertEquals(key.publicKey.substringBeforeLast(' '),publicFromPrivate(pem))
  sshKeygen(pem)?.let{assertEquals(key.publicKey.substringBeforeLast(' '),it)}
  val provider=store.provider(key.id){null};assertEquals(key.publicKey.split(' ')[1],SshCrypto.b64(net.schmizz.sshj.common.Buffer.PlainBuffer().putPublicKey(provider.public).compactData))
 }
 @Test fun rsaGenerateMatchesSshKeygen(){
  val store=SshKeyStore(context);val key=store.generate("srv","rsa")
  assertEquals("ssh-rsa",key.type);val pem=store.privatePem(key.id);assertTrue(pem.contains("BEGIN RSA PRIVATE KEY"))
  assertEquals(key.publicKey.substringBeforeLast(' '),publicFromPrivate(pem))
  sshKeygen(pem)?.let{assertEquals(key.publicKey.substringBeforeLast(' '),it)}
 }
 @Test fun passphraseLayerNeedsPassphrase(){
  val store=SshKeyStore(context);val key=store.generate("p",passphrase="geheim".toCharArray())
  assertTrue(key.needsPassphrase)
  try{store.provider(key.id){"fout".toCharArray()}.private;fail()}catch(e:SshKeyException){assertEquals("Onjuiste wachtwoordzin",e.message)}
  assertNotNull(store.provider(key.id){"geheim".toCharArray()}.private)
 }
 @Test fun importRoundTripAndRename(){
  val store=SshKeyStore(context);val gen=store.generate("a");val pem=store.privatePem(gen.id)
  val imported=store.import("Werk",pem);assertEquals(gen.publicKey.split(' ')[1],imported.publicKey.split(' ')[1]);assertEquals(gen.fingerprint,imported.fingerprint);assertEquals("none",imported.protection)
  val renamed=store.rename(imported.id,"Werk 2")!!;assertTrue(renamed.publicKey.endsWith(" werk-2@pocket-office"))
  try{store.import("x","not a key");fail()}catch(_:Exception){}
 }
 @Test fun importEncryptedOpenSshKey(){
  val bin=listOf("/usr/bin/ssh-keygen","/opt/homebrew/bin/ssh-keygen").firstOrNull{File(it).canExecute()}?:return
  val dir=java.nio.file.Files.createTempDirectory("kg").toFile();val f=File(dir,"id")
  assertEquals(0,ProcessBuilder(bin,"-q","-t","ed25519","-N","pw123","-C","x","-f",f.path).start().waitFor())
  val store=SshKeyStore(context)
  try{store.import("enc",f.readText());fail()}catch(e:SshKeyException){assertEquals("Wachtwoordzin vereist",e.message)}
  val key=store.import("enc",f.readText(),"pw123".toCharArray())
  assertEquals("openssh",key.protection);assertEquals(File(dir,"id.pub").readText().split(' ').take(2).joinToString(" "),key.publicKey.substringBeforeLast(' '))
  assertNotNull(store.provider(key.id){"pw123".toCharArray()}.private);dir.deleteRecursively()
 }
 @Test fun deleteWarnsWhileInUse(){
  val keys=SshKeyStore(context);val hosts=SshHostStore(context);val key=keys.generate("k")
  hosts.save(SshHost("h1","Pi","pi.local",22,"pi","key",key.id));hosts.save(SshHost("h2","Nas","nas",2222,"root","password",key.id))
  val blocked=keys.delete(key.id,hosts);assertEquals(listOf("h1"),blocked.map{it.id});assertNotNull(keys.key(key.id))
  keys.delete(key.id,hosts,confirmed=true);assertNull(keys.key(key.id));assertEquals("password",hosts.host("h1")!!.auth);assertEquals("",hosts.host("h1")!!.keyId)
 }
 @Test fun hostStoreRoundTripAndPasswordSealed(){
  val hosts=SshHostStore(context)
  hosts.save(SshHost("a","Pi","pi.local",22,"pi","key+password","k1","tmux attach"));hosts.save(SshHost("b","","nas",2222,"root","password"))
  assertEquals(2,SshHostStore(context).hosts().size);assertEquals("root@nas:2222",hosts.host("b")!!.label);assertEquals("tmux attach",hosts.host("a")!!.startup)
  hosts.setPassword("b","s3cret".toCharArray());assertTrue(hosts.host("b")!!.hasPassword);assertEquals("s3cret",String(hosts.password("b")!!))
  assertFalse(context.getSharedPreferences("ssh-hosts",0).all.values.any{it.toString().contains("s3cret")})
  hosts.touch("b",100);hosts.touch("a",50);assertEquals(listOf("b","a"),hosts.ordered().map{it.id})
  hosts.save(hosts.host("b")!!.copy(name="NAS"));assertTrue(hosts.host("b")!!.hasPassword)
  hosts.remove("b");assertNull(hosts.password("b"));assertEquals(listOf("a"),hosts.hosts().map{it.id})
  assertNull(SshHost.read(org.json.JSONObject().put("id","x").put("host","").put("user","u")))
 }
 @Test fun knownHostsTofu(){
  val kh=SshKnownHosts(context);val blob=byteArrayOf(0,0,0,11)+"ssh-ed25519".toByteArray()+byteArrayOf(1,2,3)
  assertTrue(kh.check("h",22,"ssh-ed25519",blob) is SshKnownHosts.Check.Unknown)
  kh.trust("h",22,"ssh-ed25519",blob);assertEquals(SshKnownHosts.Check.Trusted,SshKnownHosts(context).check("h",22,"ssh-ed25519",blob))
  assertTrue(kh.check("h",2222,"ssh-ed25519",blob) is SshKnownHosts.Check.Unknown)
  val changed=kh.check("h",22,"ssh-ed25519",blob+byteArrayOf(9));assertTrue(changed is SshKnownHosts.Check.Changed)
  assertEquals(listOf("ssh-ed25519"),kh.algorithms("h",22))
 }
 @Test fun dockItemSsh(){
  val item=DockItem.ssh("a","Pi");assertEquals("ssh:a",item.id);assertEquals("SSH",item.app)
  assertEquals(item,DockItem.read(item.json()));assertNull(DockItem.read(item.json().put("id","ssh:b")));assertNull(DockItem.read(item.json().put("target","")))
 }
}
