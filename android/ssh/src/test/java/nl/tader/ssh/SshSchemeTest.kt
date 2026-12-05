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
class SshSchemeTest {
 private lateinit var activity:EpocActivity
 @Before fun setUp(){SshCrypto.box={MemoryBox()};activity=Robolectric.buildActivity(EpocActivity::class.java).setup().visible().get();Ui.setLanguage(activity,"nl");listOf("ssh-keys","ssh-hosts","ssh-known-hosts","ssh-schemes","system-pins","chrome").forEach{activity.getSharedPreferences(it,0).edit().clear().commit()}}
 private fun all(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{all(v.getChildAt(it))}else emptyList())
 private fun idle()=Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

 @Test fun builtInPalettesAreCompleteAndUpstream(){
  assertEquals(listOf("catppuccin-latte","catppuccin-frappe","catppuccin-macchiato","catppuccin-mocha","dracula","nord","gruvbox-dark","gruvbox-light","solarized-dark","solarized-light"),SshSchemes.BUILT_IN.map{it.id})
  (SshSchemes.BUILT_IN+SshSchemes.system()).forEach{s->assertEquals(s.id,16,s.ansi.size);assertEquals(s.id,SshSchemes.PALETTE_SIZE,s.palette().size);assertTrue(s.builtIn);assertTrue(s.palette().all{it in 0..0xffffff})}
  fun b(id:String)=SshSchemes.BUILT_IN.first{it.id==id}
  assertEquals(0x1e1e2e,b("catppuccin-mocha").background);assertEquals(0xcdd6f4,b("catppuccin-mocha").foreground);assertEquals(0xf38ba8,b("catppuccin-mocha").ansi[1])
  assertEquals(0xeff1f5,b("catppuccin-latte").background);assertEquals(0xd20f39,b("catppuccin-latte").ansi[1])
  assertEquals(0x303446,b("catppuccin-frappe").background);assertEquals(0x24273a,b("catppuccin-macchiato").background)
  assertEquals(0x282a36,b("dracula").background);assertEquals(0xff5555,b("dracula").ansi[1]);assertEquals(0x6272a4,b("dracula").ansi[8])
  assertEquals(0x2e3440,b("nord").background);assertEquals(0x8fbcbb,b("nord").ansi[14])
  assertEquals(0xfb4934,b("gruvbox-dark").ansi[9]);assertEquals(0x9d0006,b("gruvbox-light").ansi[9]);assertEquals(0xfbf1c7,b("gruvbox-light").background)
  assertEquals(0x002b36,b("solarized-dark").background);assertEquals(0xfdf6e3,b("solarized-light").background);assertEquals(b("solarized-dark").ansi,b("solarized-light").ansi);assertEquals(0xcb4b16,b("solarized-dark").ansi[9])
  assertEquals(listOf("Systeem")+SshSchemes.BUILT_IN.map{it.name},SshSchemeStore(activity).all().map{it.name})
 }

 @Test fun parsesITerm2(){
  fun c(key:String,r:Double,g:Double,b:Double)="<key>$key</key>\n\t<dict>\n\t\t<key>Alpha Component</key>\n\t\t<real>1</real>\n\t\t<key>Blue Component</key>\n\t\t<real>$b</real>\n\t\t<key>Color Space</key>\n\t\t<string>sRGB</string>\n\t\t<key>Green Component</key>\n\t\t<real>$g</real>\n\t\t<key>Red Component</key>\n\t\t<real>$r</real>\n\t</dict>\n"
  val xml="<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n<plist version=\"1.0\">\n<dict>\n"+
   (0..15).joinToString(""){c("Ansi $it Color",it/15.0,0.0,1.0)}+c("Background Color",0.1176470588,0.1176470588,0.1803921569)+c("Foreground Color",1.0,1.0,1.0)+c("Cursor Color",0.5,0.5,0.5)+c("Selection Color",0.2,0.2,0.2)+"</dict>\n</plist>\n"
  val s=SshSchemes.parse(xml,"Mijn iTerm").single()
  assertEquals("Mijn iTerm",s.name);assertFalse(s.builtIn);assertEquals(16,s.ansi.size)
  assertEquals(0x1e1e2e,s.background);assertEquals(0xffffff,s.foreground);assertEquals(0x808080,s.cursor)
  assertEquals(0x0000ff,s.ansi[0]);assertEquals(0xff00ff,s.ansi[15]);assertEquals(0x1100ff,s.ansi[1])
 }

 @Test fun parsesWindowsTerminal(){
  val one="""{"name":"Campbell","foreground":"#CCCCCC","background":"#0C0C0C","cursorColor":"#FFFFFF","selectionBackground":"#FFFFFF",
   "black":"#0C0C0C","red":"#C50F1F","green":"#13A10E","yellow":"#C19C00","blue":"#0037DA","purple":"#881798","cyan":"#3A96DD","white":"#CCCCCC",
   "brightBlack":"#767676","brightRed":"#E74856","brightGreen":"#16C60C","brightYellow":"#F9F1A5","brightBlue":"#3B78FF","brightPurple":"#B4009E","brightCyan":"#61D6D6","brightWhite":"#F2F2F2"}"""
  val s=SshSchemes.parse(one,"x").single()
  assertEquals("Campbell",s.name);assertEquals(0x0c0c0c,s.background);assertEquals(0xcccccc,s.foreground);assertEquals(0xffffff,s.cursor)
  assertEquals(0x881798,s.ansi[5]);assertEquals(0xb4009e,s.ansi[13]);assertEquals(0xf2f2f2,s.ansi[15])
  val settings="""{"profiles":{},"schemes":[$one,{"name":"Mini","foreground":"#fff","background":"#000","black":"#000","red":"#f00","green":"#0f0","yellow":"#ff0","blue":"#00f","magenta":"#f0f","cyan":"#0ff","white":"#fff"}]}"""
  val list=SshSchemes.parse(settings,"x")
  assertEquals(listOf("Campbell","Mini"),list.map{it.name})
  val mini=list[1];assertEquals(0xff00ff,mini.ansi[5]);assertEquals(mini.ansi.take(8),mini.ansi.drop(8));assertEquals(mini.foreground,mini.cursor)
 }

 @Test fun parsesXresourcesAndBase16(){
  val xres="""! Base16 Tomorrow Night
#define base00 #1d1f21
#define base08 #cc6666
*.foreground:   #c5c8c6
*.background:   base00
*.cursorColor:  #c5c8c6
*.color0:       base00
*.color1:       base08
URxvt*color2:   #b5bd68
*color3:        #f0c674
*.color4:       #81a2be
XTerm.color5:   #b294bb
*.color6:       rgb:8a/be/b7
*.color7:       #c5c8c6
*.color8:       #969896
*.color15:      #ffffff"""
  val s=SshSchemes.parse(xres,"Tomorrow").single()
  assertEquals(0x1d1f21,s.background);assertEquals(0xcc6666,s.ansi[1]);assertEquals(0xb5bd68,s.ansi[2]);assertEquals(0xb294bb,s.ansi[5]);assertEquals(0x8abeb7,s.ansi[6])
  assertEquals(0x969896,s.ansi[8]);assertEquals(0xcc6666,s.ansi[9]);assertEquals(0xffffff,s.ansi[15]);assertEquals(0xc5c8c6,s.cursor)
  val kv="foreground=#fff\nbackground = 000000\ncursor=#f80\n"+(0..15).joinToString("\n"){"color$it=#${"%02x".format(it*16)}0000"}
  val k=SshSchemes.parse(kv,"kv").single()
  assertEquals(0xffffff,k.foreground);assertEquals(0,k.background);assertEquals(0xff8800,k.cursor);assertEquals(0xf00000,k.ansi[15])
  val base16="""scheme: "Ocean"
author: "Chris Kempson (http://chriskempson.com)"
base00: "2b303b"
base01: "343d46"
base02: "4f5b66"
base03: "65737e"
base04: "a7adba"
base05: "c0c5ce"
base06: "dfe1e8"
base07: "eff1f5"
base08: "bf616a"
base09: "d08770"
base0A: "ebcb8b"
base0B: "a3be8c"
base0C: "96b5b4"
base0D: "8fa1b3"
base0E: "b48ead"
base0F: "ab7967""""
  val o=SshSchemes.parse(base16,"b16").single()
  assertEquals("Ocean",o.name);assertEquals(0x2b303b,o.background);assertEquals(0xc0c5ce,o.foreground);assertEquals(0xbf616a,o.ansi[1]);assertEquals(0xa3be8c,o.ansi[2]);assertEquals(0x8fa1b3,o.ansi[4]);assertEquals(0x65737e,o.ansi[8]);assertEquals(0xeff1f5,o.ansi[15])
  assertThrows(IllegalArgumentException::class.java){SshSchemes.parse("hello world\nno colours here","x")}
  assertThrows(IllegalArgumentException::class.java){SshSchemes.parse("foreground=#fff\nbackground=#000","x")}
 }

 @Test fun storeKeepsBuiltInsReadOnlyAndPersistsUserSchemes(){
  val store=SshSchemeStore(activity)
  assertEquals(SshSchemes.SYSTEM,store.defaultId())
  assertThrows(IllegalArgumentException::class.java){store.save(SshSchemes.BUILT_IN.first())}
  val copy=store.duplicate("nord")!!
  assertEquals("Nord (kopie)",copy.name);assertFalse(copy.builtIn);assertEquals(SshSchemes.BUILT_IN.first{it.id=="nord"}.palette(),copy.palette())
  store.save(copy.copy(background=0x123456))
  val reread=SshSchemeStore(activity).scheme(copy.id)!!;assertEquals(0x123456,reread.background);assertEquals(copy.ansi,reread.ansi)
  store.setDefault(copy.id);assertEquals(copy.id,store.resolve("").id);assertEquals("dracula",store.resolve("dracula").id);assertEquals(copy.id,store.resolve("gone").id)
  assertFalse(store.delete("nord"));assertTrue(store.delete(copy.id));assertEquals(SshSchemes.SYSTEM,store.defaultId());assertNull(store.scheme(copy.id))
  val hosts=SshHostStore(activity);hosts.save(SshHost("h","H","h.local",22,"u","password",scheme="gruvbox-dark"));assertEquals("gruvbox-dark",hosts.host("h")!!.scheme)
 }

 @Test fun hostListWhenNoSessionIsOpen(){
  assertEquals("hosts",SshSessionLogic.initialMode(emptyList()))
  assertEquals("hosts",SshSessionLogic.afterClose(listOf("s1"),"s1","s1"))
  assertEquals("s2",SshSessionLogic.afterClose(listOf("s1","s2"),"s1","s1"))
  assertEquals("s1",SshSessionLogic.afterClose(listOf("s1","s2"),"s2","s2"))
  assertEquals("s3",SshSessionLogic.afterClose(listOf("s1","s2","s3"),"s1","s3"))
  assertEquals("keys",SshSessionLogic.afterClose(listOf("s1"),"s1","keys"))
  // Closing the last session: the host list focuses the closed session's host, whatever row it now sits in.
  assertEquals("qa",SshSessionLogic.hostAfterClose("hosts","qa","docker"))
  assertEquals("docker",SshSessionLogic.hostAfterClose("s2","qa","docker"))
  assertEquals("docker",SshSessionLogic.hostAfterClose("keys","qa","docker"))
  fun key(id:String,created:Long)=SshKey(id,id,"ssh-ed25519","pub","fp","none",created)
  assertEquals("",SshSessionLogic.defaultKey(emptyList(),null))
  assertEquals("a",SshSessionLogic.defaultKey(listOf(key("a",1)),null))
  assertEquals("b",SshSessionLogic.defaultKey(listOf(key("a",1),key("b",5)),""))
  assertEquals("a",SshSessionLogic.defaultKey(listOf(key("a",1),key("b",5)),"a"))
  // Integration: the top toolbar lists sessions only; closing the last session shows the host list again.
  SshHostStore(activity).save(SshHost("lo","Lo","127.0.0.1",1,"u","password"))
  SshHostStore(activity).save(SshHost("dk","Docker","192.0.2.9",22,"u","password",lastUsed=5))
  activity.open(SshApp());idle()
  val ws=all(activity.window.decorView).filterIsInstance<SshWorkspace>().single()
  assertEquals("hosts",ws.mode());assertTrue(ws.tabCommands().isEmpty())
  fun rows()=all(activity.window.decorView).filter{it.tag=="lo"||it.tag=="dk"}.filter{it.isShown}
  assertEquals(listOf("dk","lo"),rows().map{it.tag})
  rows().first{it.tag=="lo"}.requestFocus();idle()
  assertFalse(ws.menuCommands().map{it.id}.let{"ssh.tab.hosts" !in it||"ssh.tab.keys" !in it})
  ws.connect("lo");idle()
  assertEquals(1,ws.tabCommands().size);assertEquals(ws.sessionIds().single(),ws.mode())
  ws.menuCommands().first{it.id=="ssh.disconnect"}.action();idle()
  assertEquals("hosts",ws.mode());assertTrue(ws.sessionIds().isEmpty())
  // Lo moved to the top (last used); the focus follows Lo, not the old row index (now Docker).
  assertEquals(listOf("lo","dk"),rows().map{it.tag})
  assertEquals("lo",activity.window.decorView.findFocus()?.tag)
  assertTrue(ws.menuCommands().first{it.id=="ssh.connect"}.enabledNow!!())
 }

 @Test fun fullscreenKeysAndImmersiveShell(){
  assertTrue(SshFullscreen.isToggle(KeyEvent.KEYCODE_ENTER,alt=true));assertTrue(SshFullscreen.isToggle(KeyEvent.KEYCODE_F,alt=true))
  assertFalse(SshFullscreen.isToggle(KeyEvent.KEYCODE_ENTER,alt=false));assertFalse(SshFullscreen.isToggle(KeyEvent.KEYCODE_F,alt=true,ctrl=true));assertFalse(SshFullscreen.isToggle(KeyEvent.KEYCODE_F,alt=true,shift=true));assertFalse(SshFullscreen.isToggle(KeyEvent.KEYCODE_B,alt=true))
  SshHostStore(activity).save(SshHost("lo","Lo","127.0.0.1",1,"u","password"))
  activity.open(SshApp());idle()
  val ws=all(activity.window.decorView).filterIsInstance<SshWorkspace>().single()
  val shell=all(activity.window.decorView).filterIsInstance<EpocShell>().single()
  val cmd=ws.menuCommands().first{it.id=="ssh.fullscreen"};assertEquals("Alt+Enter",cmd.shortcutLabel);assertEquals("Beeld",cmd.group)
  ws.connect("lo");idle()
  val term=all(activity.window.decorView).filterIsInstance<SshTerminalView>().single();term.requestFocus();assertTrue(term.isFocused)
  val sent=mutableListOf<Byte>();val forward=term.send;term.send={sent+=it.toList();forward(it)}
  val rail=(shell.getChildAt(1) as ViewGroup).getChildAt(1);val top=shell.getChildAt(0)
  fun press(code:Int,meta:Int){activity.dispatchKeyEvent(KeyEvent(0,0,KeyEvent.ACTION_DOWN,code,0,meta));activity.dispatchKeyEvent(KeyEvent(0,0,KeyEvent.ACTION_UP,code,0,meta))}
  val alt=KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
  press(KeyEvent.KEYCODE_ENTER,alt);idle()
  assertTrue(shell.isImmersive());assertTrue(ws.isFullscreen());assertEquals(View.GONE,rail.visibility);assertEquals(View.GONE,top.visibility)
  assertTrue(activity.window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION!=0)
  assertTrue(activity.window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN!=0)
  val flags={activity.window.attributes.flags}
  assertTrue("API 27: window FLAG_FULLSCREEN, so no blank status-bar band",flags() and android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN!=0)
  assertEquals("no stable insets keeping the status-bar gap",0,activity.window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
  assertTrue("prefs untouched",shell.rightVisible())
  press(KeyEvent.KEYCODE_F,alt);idle()
  assertFalse(shell.isImmersive());assertEquals(View.VISIBLE,rail.visibility);assertEquals(0,activity.window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN)
  assertEquals("FLAG_FULLSCREEN cleared on toggle off",0,flags() and android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
  assertTrue("Alt+Enter/Alt+F stay out of the PTY",sent.isEmpty())
  press(KeyEvent.KEYCODE_B,alt);assertEquals(listOf(27.toByte(),'b'.code.toByte()),sent)
  press(KeyEvent.KEYCODE_ENTER,alt);idle();assertTrue(shell.isImmersive())
  ws.menuCommands().first{it.id=="ssh.disconnect"}.action();idle()
  assertFalse("leaving the session restores the chrome",shell.isImmersive());assertEquals(View.VISIBLE,rail.visibility)
  assertEquals(0,flags() and android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);assertEquals(0,activity.window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN)
  // Leaving the app while fullscreen restores the window too.
  ws.connect("lo");idle();press(KeyEvent.KEYCODE_ENTER,alt);idle();assertTrue(shell.isImmersive());assertTrue(flags() and android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN!=0)
  activity.open(object:EpocApp{override val name="Other";override fun create(host:EpocHost):View=android.widget.FrameLayout(host.activity)});idle()
  assertEquals("app leave clears FLAG_FULLSCREEN",0,flags() and android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);assertEquals(0,activity.window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN)
 }

 @Test fun hostEditorPreselectsOnlyKey(){
  val k=SshKeyStore(activity).generate("only")
  activity.open(SshApp());idle()
  val ws=all(activity.window.decorView).filterIsInstance<SshWorkspace>().single()
  ws.editHost(null);idle()
  val d=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
  val spinners=all(d.window!!.decorView).filterIsInstance<android.widget.Spinner>()
  assertEquals(3,spinners.size);assertEquals(0,spinners[0].selectedItemPosition);assertEquals("only key preselected for auth=Sleutel",1,spinners[1].selectedItemPosition)
  assertTrue(spinners[1].selectedItem.toString().startsWith(k.name));assertEquals(0,spinners[2].selectedItemPosition)
 }

 @Test fun fontSizeStepAndClamp(){
  assertEquals(14,SshFontSize.step(13,1));assertEquals(12,SshFontSize.step(13,-1));assertEquals(18,SshFontSize.step(16,1));assertEquals(16,SshFontSize.step(17,-1));assertEquals(18,SshFontSize.step(17,1))
  assertEquals(SshFontSize.MAX,SshFontSize.step(SshFontSize.MAX,1));assertEquals(SshFontSize.MIN,SshFontSize.step(SshFontSize.MIN,-1));assertEquals(SshFontSize.MAX,SshFontSize.step(99,0));assertEquals(SshFontSize.MIN,SshFontSize.step(2,0))
  var v=SshFontSize.MIN;repeat(40){v=SshFontSize.step(v,1)};assertEquals(SshFontSize.MAX,v);repeat(40){v=SshFontSize.step(v,-1)};assertEquals(SshFontSize.MIN,v)
  assertEquals(26,SshFontSize.pinch(13,2f));assertEquals(SshFontSize.MAX,SshFontSize.pinch(20,5f));assertEquals(SshFontSize.MIN,SshFontSize.pinch(13,.1f))
  assertEquals(16,SshFontSize.resolve(16,13));assertEquals(11,SshFontSize.resolve(0,11));assertEquals(SshFontSize.DEFAULT,SshFontSize.resolve(0,0));assertEquals(SshFontSize.MAX,SshFontSize.resolve(90,13))
  assertEquals("14 pt · 120×38",SshFontSize.label(14,120,38))
 }

 @Test fun zoomChangesTerminalFontPerHost(){
  val hosts=SshHostStore(activity);hosts.save(SshHost("lo","Lo","127.0.0.1",1,"u","password"))
  activity.open(SshApp());idle()
  val ws=all(activity.window.decorView).filterIsInstance<SshWorkspace>().single()
  ws.connect("lo");idle()
  val term=all(activity.window.decorView).filterIsInstance<SshTerminalView>().single();term.requestFocus()
  assertEquals(SshFontSize.DEFAULT,term.fontSize);val cols=term.columns();assertTrue(cols>0)
  val sizes=mutableListOf<Pair<Int,Int>>();val forward=term.resized;term.resized={c,r->sizes+=c to r;forward(c,r)}
  val sent=mutableListOf<Byte>();term.send={sent+=it.toList()}
  fun ctrl(code:Int){val m=KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON;activity.dispatchKeyEvent(KeyEvent(0,0,KeyEvent.ACTION_DOWN,code,0,m));activity.dispatchKeyEvent(KeyEvent(0,0,KeyEvent.ACTION_UP,code,0,m))}
  ctrl(KeyEvent.KEYCODE_EQUALS);idle()
  assertEquals(14,term.fontSize);assertEquals(14,hosts.host("lo")!!.fontSize);assertTrue("PTY size re-sent",sizes.isNotEmpty());assertEquals(term.columns() to term.rows(),sizes.last());assertTrue("zoom keys stay out of the PTY",sent.isEmpty())
  assertTrue(ws.statusText().toString().endsWith(SshFontSize.label(14,term.columns(),term.rows())))
  ws.menuCommands().first{it.id=="zoom.in"}.action();assertEquals(15,term.fontSize)
  ctrl(KeyEvent.KEYCODE_MINUS);assertEquals(14,term.fontSize)
  hosts.setDefaultFontSize(11);ctrl(KeyEvent.KEYCODE_0);assertEquals(11,term.fontSize);assertEquals(0,hosts.host("lo")!!.fontSize)
  ws.menuCommands().first{it.id=="zoom.in"}.action();assertEquals(12,hosts.host("lo")!!.fontSize)
  ws.menuCommands().first{it.id=="ssh.disconnect"}.action();idle();ws.connect("lo");idle()
  assertEquals("remembered per host",12,all(activity.window.decorView).filterIsInstance<SshTerminalView>().single().fontSize)
  hosts.save(SshHost("other","O","127.0.0.1",1,"u","password"));ws.connect("other");idle()
  assertEquals("global default",11,ws.sessionIds().size.let{all(activity.window.decorView).filterIsInstance<SshTerminalView>().first{it.visibility==View.VISIBLE}.fontSize})
 }

 @Test fun schemeAppliesToTerminalPalette(){
  val term=SshTerminalView(activity);activity.setContentView(term,ViewGroup.LayoutParams(800,400))
  term.measure(View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY));term.layout(0,0,800,400)
  val mocha=SshSchemes.BUILT_IN.first{it.id=="catppuccin-mocha"};term.scheme=mocha
  val c=term.emulator!!.mColors.mCurrentColors
  assertEquals(0xff1e1e2e.toInt(),c[com.termux.terminal.TextStyle.COLOR_INDEX_BACKGROUND]);assertEquals(0xfff38ba8.toInt(),c[1]);assertEquals(0xfff5e0dc.toInt(),c[com.termux.terminal.TextStyle.COLOR_INDEX_CURSOR])
  term.scheme=null;assertEquals(0xff000000.toInt() or (UiStyle.current().paper and 0xffffff),c[com.termux.terminal.TextStyle.COLOR_INDEX_BACKGROUND])
 }
}
