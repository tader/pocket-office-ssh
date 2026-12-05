package nl.tader.ssh
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import nl.tader.toolkit.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[27],qualifiers="land-xhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class SshTerminalTest {
 private lateinit var activity:EpocActivity
 @Before fun setUp(){SshCrypto.box={MemoryBox()};activity=Robolectric.buildActivity(EpocActivity::class.java).setup().visible().get();Ui.setLanguage(activity,"nl");listOf("ssh-keys","ssh-hosts","ssh-known-hosts","system-pins").forEach{activity.getSharedPreferences(it,0).edit().clear().commit()}}
 private fun all(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{all(v.getChildAt(it))}else emptyList())
 private fun bytes(vararg b:Int)=b.map{it.toByte()}.toByteArray().toList()
 private fun enc(code:Int,ch:Char?=null,ctrl:Boolean=false,alt:Boolean=false,shift:Boolean=false,app:Boolean=false)=SshKeys.encode(code,ch?.code?:0,ctrl,alt,shift,app)?.toList()

 @Test fun rawKeyEncoding(){
  assertEquals(bytes(27),enc(KeyEvent.KEYCODE_ESCAPE))
  assertEquals(bytes(3),enc(KeyEvent.KEYCODE_C,'c',ctrl=true))
  assertEquals(bytes(4),enc(KeyEvent.KEYCODE_D,'d',ctrl=true))
  assertEquals(bytes(26),enc(KeyEvent.KEYCODE_Z,'z',ctrl=true))
  assertEquals(bytes(0),enc(KeyEvent.KEYCODE_SPACE,' ',ctrl=true))
  assertEquals(bytes(9),enc(KeyEvent.KEYCODE_TAB,'\t'))
  assertEquals("\u001b[Z".toByteArray().toList(),enc(KeyEvent.KEYCODE_TAB,'\t',shift=true))
  assertEquals("\u001b[A".toByteArray().toList(),enc(KeyEvent.KEYCODE_DPAD_UP))
  assertEquals("\u001bOA".toByteArray().toList(),enc(KeyEvent.KEYCODE_DPAD_UP,app=true))
  assertEquals("\u001b[1;5C".toByteArray().toList(),enc(KeyEvent.KEYCODE_DPAD_RIGHT,ctrl=true))
  assertEquals(bytes(27,'x'.code),enc(KeyEvent.KEYCODE_X,'x',alt=true))
  assertEquals(bytes(13),enc(KeyEvent.KEYCODE_ENTER,'\n'))
  assertEquals(bytes(127),enc(KeyEvent.KEYCODE_DEL))
  assertEquals(bytes('|'.code),enc(KeyEvent.KEYCODE_I,'|'))
  assertEquals("é".toByteArray().toList(),enc(KeyEvent.KEYCODE_UNKNOWN,'é'))
 }

 @Test fun focusedTerminalReceivesShellKeysButMenuStaysGlobal(){
  val sent=mutableListOf<Byte>();val term=SshTerminalView(activity).apply{send={sent+=it.toList()}}
  activity.open(object:EpocApp{override val name="SSH";override fun create(host:EpocHost)=host.shell(name,term,listOf(EpocCommand("Nieuwe host",shortcutKey=KeyEvent.KEYCODE_N,id="x.new"){fail("Ctrl+N must reach the PTY")}))})
  Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();term.requestFocus();assertTrue(term.isFocused);assertTrue(term.width>0)
  fun press(code:Int,meta:Int=0){activity.dispatchKeyEvent(KeyEvent(0,0,KeyEvent.ACTION_DOWN,code,0,meta));activity.dispatchKeyEvent(KeyEvent(0,0,KeyEvent.ACTION_UP,code,0,meta))}
  press(KeyEvent.KEYCODE_ESCAPE);press(KeyEvent.KEYCODE_C,KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON);press(KeyEvent.KEYCODE_N,KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON);press(KeyEvent.KEYCODE_TAB);press(KeyEvent.KEYCODE_A)
  assertEquals(bytes(27,3,14,9,'a'.code),sent)
  assertTrue(term.wantsKey(KeyEvent(0,0,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_V,0,KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)))
  assertFalse(term.wantsKey(KeyEvent(0,0,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_C,0,KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)))
  sent.clear();press(KeyEvent.KEYCODE_M,KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
  assertTrue("Ctrl+M must not reach the PTY",sent.isEmpty())
  assertEquals("menu",activity.captureUiContext().getString("overlay"))
 }

 @Test fun emulatorRendersRemoteBytes(){
  val term=SshTerminalView(activity);activity.setContentView(term,android.view.ViewGroup.LayoutParams(800,400));term.layout(0,0,800,400)
  val sizes=mutableListOf<Pair<Int,Int>>();term.resized={c,r->sizes+=c to r}
  term.measure(View.MeasureSpec.makeMeasureSpec(1000,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(500,View.MeasureSpec.EXACTLY));term.layout(0,0,1000,500)
  assertTrue(term.columns()>20);assertEquals(term.columns() to term.rows(),sizes.last())
  val b="hallo \u001b[1mwereld\u001b[0m\r\n$ ".toByteArray();term.append(b,b.size)
  assertTrue(term.screenText().contains("hallo wereld"))
 }

 @Test fun keyGenerationLeavesWorkspaceUsableAndDoesNotStealTheView(){
  activity.open(SshApp());val ws=all(activity.window.decorView).filterIsInstance<SshWorkspace>().single();ws.show("keys")
  val field=ws.javaClass.getDeclaredField("worker").apply{isAccessible=true};val previous=field.get(ws) as java.util.concurrent.ExecutorService;val serial=java.util.concurrent.Executors.newSingleThreadExecutor();val gate=java.util.concurrent.CountDownLatch(1);field.set(ws,serial);serial.execute{gate.await()}
  try{
   ws.menuCommands().first{it.id=="ssh.key.new"}.action();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();val dialog=PopupRegistry.active().last() as android.app.AlertDialog;dialog.getButton(-1).performClick();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
   assertFalse("Key generation must not leave a modal dialog open",dialog.isShowing);EpocNotifications.toggle(activity);assertTrue("Progress remains available in the notification inbox",all(activity.window.decorView).any{it is android.widget.ProgressBar});EpocNotifications.toggle(activity)
   ws.show("hosts");gate.countDown();serial.submit{}.get(10,java.util.concurrent.TimeUnit.SECONDS);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
   assertEquals("hosts",ws.mode());assertFalse(all(activity.window.decorView).any{it is android.widget.ProgressBar});assertTrue(SshKeyStore(activity).keys().isNotEmpty())
  }finally{gate.countDown();serial.shutdownNow();previous.shutdownNow()}
 }
 @Test fun workspaceCommandsAndPins(){
  val hosts=SshHostStore(activity);hosts.save(SshHost("pi","Pi","pi.local",22,"pi","password"))
  val app=SshApp();activity.open(app)
  val ws=all(activity.window.decorView).filterIsInstance<SshWorkspace>().single()
  val ids=ws.menuCommands().map{it.id}
  listOf("ssh.connect","ssh.host.new","ssh.host.edit","ssh.disconnect","ssh.key.copy","ssh.key.new","ssh.key.import","ssh.key.delete","ssh.key.fingerprint","ssh.key.install","ssh.host.pin.dock","ssh.host.pin.system","ssh.send.esc","ssh.send.ctrlc").forEach{assertTrue(it,it in ids)}
  assertEquals(listOf("Hosts","Sleutels","Verbinden","Nieuwe host","Bewerken","Verbreken","Publieke sleutel kopiëren"),ws.railCommands().map{it.label})
  ws.menuCommands().first{it.id=="ssh.host.pin.system"}.action()
  assertEquals(listOf(DockItem.ssh("pi","Pi")),PinStore(activity).items())
  val keys=SshKeyStore(activity);val k=keys.generate("k");ws.show("keys");Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
  ws.menuCommands().first{it.id=="ssh.key.copy"}.action()
  val clip=activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
  assertEquals(k.publicKey,clip);assertTrue(clip.startsWith("ssh-ed25519 AAAA")&&clip.endsWith(" k@pocket-office"))
 }
}
