package nl.tader.ssh
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.*
import android.widget.*
import nl.tader.toolkit.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class SshApp:EpocApp,EpocTargetApp {
 override val name="SSH"
 private var workspace:SshWorkspace?=null
 private var pending:String?=null
 override fun create(host:EpocHost):View{val w=SshWorkspace(host);workspace=w;host.commands(emptyList());pending?.let{p->pending=null;w.post{w.connect(p,reuse=true)}};return host.shell(name,w,w.railCommands(),w)}
 /** Pins in the app bar and System: switches to a live session for that host, else opens one.
  *  A second session to the same host comes from the host list (Enter) or "Nieuwe sessie naar deze host". */
 override fun openTarget(target:String){val w=workspace;if(w==null)pending=target else w.connect(target,reuse=true)}
 fun connect(hostId:String)=openTarget(hostId)
}

/** ACTION_OPEN_DOCUMENT bridge; the suite activity forwards onActivityResult here. */
object SshFilePicker {
 const val REQUEST=7142
 private var callback:((String?)->Unit)?=null
 fun pick(host:EpocHost,done:(String?)->Unit){callback=done;try{host.activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),REQUEST)}catch(_:Exception){callback=null;done(null)}}
 fun result(context:Context,request:Int,ok:Boolean,data:Intent?):Boolean{
  if(request!=REQUEST)return false;val cb=callback?:return true;callback=null
  val uri=data?.data;if(!ok||uri==null){cb(null);return true}
  cb(try{context.contentResolver.openInputStream(uri)?.use{s->String(s.readBytes(64*1024),Charsets.UTF_8)}}catch(_:Exception){null});return true
 }
 private fun java.io.InputStream.readBytes(max:Int):ByteArray{val out=java.io.ByteArrayOutputStream();val buf=ByteArray(8192);while(out.size()<max){val n=read(buf);if(n<0)break;out.write(buf,0,n)};return out.toByteArray()}
}

/** Pure view rules of the workspace, kept apart for tests. */
object SshSessionLogic {
 const val HOSTS="hosts"
 /** View after closing [closing]: a background close keeps the view; else the neighbour session; with none left, the host list. */
 fun afterClose(sessions:List<String>,closing:String,mode:String):String{
  val rest=sessions.filter{it!=closing}
  if(mode!=closing&&(mode in rest||mode !in sessions))return mode
  if(rest.isEmpty())return HOSTS
  return rest[sessions.indexOf(closing).coerceIn(0,rest.size-1)]
 }
 /** Host selected after a close: back on the host list the closed session's host keeps the focus
  *  (the list re-sorts by last use, so a row index would point at another host). */
 fun hostAfterClose(next:String,closedHost:String,selected:String)=if(next==HOSTS&&closedHost.isNotBlank())closedHost else selected
 /** Shown on start and whenever no session is open: the host list, so Enter connects right away. */
 fun initialMode(sessions:List<String>)=sessions.firstOrNull()?:HOSTS
 /** Session tab label: the host label, plus " · <terminal title>" when the title adds something.
  *  Only the title part is shortened (to [max] chars), never the host. A "user@machine:" prompt prefix is dropped. */
 fun tabLabel(host:SshHost,title:String,max:Int=24,number:Int=1):String{
  val base=numbered(host.label,number)
  val same=listOf(host.label,host.name,host.host,host.target,"${host.user}@${host.host}").filter{it.isNotBlank()}
  var t=title.trim()
  if(same.any{it.equals(t,ignoreCase=true)})return base
  t=t.replaceFirst(Regex("^"+Regex.escape(host.user)+"@[^:\\s]+:\\s*"),"").trim()
  if(t.isEmpty()||same.any{it.equals(t,ignoreCase=true)})return base
  if(t.length>max)t=t.take(max-1).trimEnd()+"…"
  return "$base · $t"
 }
 /** Several sessions to one host: "docker", "docker (2)", "docker (3)"… */
 fun numbered(label:String,number:Int)=if(number<=1)label else "$label ($number)"
 /** Number for a new session to a host whose open sessions use [used]: the lowest free one, so closing
  *  "docker (2)" and opening again gives "(2)" back while the other sessions keep their numbers. */
 fun nextNumber(used:Collection<Int>):Int{var n=1;while(n in used)n++;return n}
 /** Pins/openTarget: the session to switch to for [hostId], from the live sessions as (session id, host id);
  *  the shown session when it is one of them, else the first. Null: open a new session. */
 fun reuse(live:List<Pair<String,String>>,mode:String,hostId:String):String?{val mine=live.filter{it.second==hostId}.map{it.first};return mine.firstOrNull{it==mode}?:mine.firstOrNull()}
 /** Key preselected in the host editor for key auth: the host's own key, else the most recently created key. */
 fun defaultKey(keys:List<SshKey>,existing:String?):String = keys.firstOrNull{it.id==existing}?.id?:keys.maxByOrNull{it.created}?.id?:""
}

internal class SshSessionTab(val id:String,val host:SshHost,val view:SshTerminalView,val number:Int=1){
 var connection:SshConnection?=null
 var state="Verbinden…"
 var title=""  // terminal (OSC) title; the tab label adds the host, see SshSessionLogic.tabLabel
 val writer=Executors.newSingleThreadExecutor()
 @Volatile var open=true
}

internal class SshWorkspace(private val host:EpocHost):LinearLayout(host.activity),EpocCommandProvider,EpocStatusProvider {
 private val main=Handler(Looper.getMainLooper())
 private val worker=Executors.newCachedThreadPool()
 private val hosts=SshHostStore(context)
 private val keys=SshKeyStore(context)
 private val known=SshKnownHosts(context)
 private val schemes=SshSchemeStore(context)
 private val tabs=mutableListOf<SshSessionTab>()
 private var mode=SshSessionLogic.initialMode(emptyList())
 private var selectedHost=""
 private var selectedKey=""
 private val toolbar=LinearLayout(context).apply{tag=TopToolbar{true};gravity=Gravity.CENTER_VERTICAL}
 private val body=FrameLayout(context)
 private lateinit var listZoom:ContentZoom
 private val hostPanel=LinearLayout(context).apply{orientation=VERTICAL}
 private val keyPanel=LinearLayout(context).apply{orientation=VERTICAL}
 private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
 private fun t(nl:String,en:String)=UiStyle.label(en,nl)
 init{
  orientation=VERTICAL;UiStyle.bindSurface(this)
  addView(toolbar,LayoutParams(-1,dp(36)));UiStyle.watch(toolbar,"ssh-toolbar"){toolbar.setBackgroundColor(UiStyle.current().surface)}
  addView(body,LayoutParams(-1,0,1f))
  // Suite zoom scales only the host/key tables; in a session it changes the terminal font size instead.
  val panels=FrameLayout(context);panels.addView(hostPanel,FrameLayout.LayoutParams(-1,-1));panels.addView(keyPanel,FrameLayout.LayoutParams(-1,-1))
  listZoom=ContentZoom(context,"SSH",panels);body.addView(listZoom,FrameLayout.LayoutParams(-1,-1))
  selectedHost=hosts.ordered().firstOrNull()?.id?:""
  refresh()
 }
 private fun currentTab()=tabs.firstOrNull{it.id==mode}
 private fun selectedHostObj()=hosts.host(selectedHost)
 private fun currentHost()=currentTab()?.host?.let{hosts.host(it.id)?:it}?:if(mode=="hosts")selectedHostObj() else null
 private fun keyForCopy():SshKey? = if(mode=="keys")keys.key(selectedKey) else currentHost()?.keyId?.takeIf{it.isNotBlank()}?.let{keys.key(it)}

 // ---- commands --------------------------------------------------------------------------
 private fun cmd(label:String,id:String,group:String,key:Int=0,shortcut:String?=null,shift:Boolean=false,enabled:(()->Boolean)?=null,checked:(()->Boolean)?=null,menuPath:List<String> = emptyList(),action:()->Unit)=EpocCommand(label,group=group,shortcutKey=key,shortcutLabel=shortcut,shortcutShift=shift,id=id,menuPath=menuPath,enabledNow=enabled,checkedNow=checked,action=action)
 private val connectCmd=cmd("Verbinden","ssh.connect","Host",shortcut="Enter",enabled={mode=="hosts"&&selectedHostObj()!=null}){selectedHostObj()?.let{connect(it.id)}}
 private val newHostCmd=cmd("Nieuwe host","ssh.host.new","Host",KeyEvent.KEYCODE_N,"Ctrl+N"){editHost(null)}
 private val editHostCmd=cmd("Bewerken","ssh.host.edit","Host",KeyEvent.KEYCODE_E,"Ctrl+E",enabled={currentHost()!=null}){currentHost()?.let{editHost(it)}}
 /** Always a new session, also when the host already has one (sprint3 item 1). */
 private val newSessionCmd=cmd("Nieuwe sessie naar deze host","ssh.session.new","Host",KeyEvent.KEYCODE_N,"Ctrl+Shift+N",shift=true,enabled={currentHost()!=null}){currentHost()?.let{connect(it.id)}}
 private val disconnectCmd=cmd("Verbreken","ssh.disconnect","Host",enabled={currentTab()!=null}){currentTab()?.let{close(it)}}
 private val copyKeyCmd=cmd("Publieke sleutel kopiëren","ssh.key.copy","Sleutels",KeyEvent.KEYCODE_C,"Ctrl+Shift+C",shift=true,enabled={keyForCopy()!=null}){keyForCopy()?.let{copyPublic(it)}}
 private val hostsCmd=cmd("Hosts","ssh.tab.hosts","Beeld",KeyEvent.KEYCODE_H,"Ctrl+Shift+H",shift=true,checked={mode=="hosts"}){show("hosts")}
 private val keysCmd=cmd("Sleutels","ssh.tab.keys","Beeld",checked={mode=="keys"}){show("keys")}
 /** Alt+Enter / Alt+F: handled by the focused terminal (the suite has no Alt shortcuts), listed here for the menu. */
 private val fullscreenCmd=cmd("Volledig scherm","ssh.fullscreen","Beeld",shortcut="Alt+Enter",enabled={currentTab()!=null},checked={isFullscreen()}){toggleFullscreen()}
 fun railCommands()=listOf(hostsCmd,keysCmd,connectCmd,newHostCmd,editHostCmd,disconnectCmd,copyKeyCmd)
 override fun menuOrder()=AppMenus.order("SSH")
 override fun menuCommands():List<EpocCommand>{
  val term={currentTab()?.connection!=null}
  fun send(label:String,id:String,bytes:ByteArray)=cmd(label,id,"Terminal",enabled=term){currentTab()?.let{s->s.writer.execute{s.connection?.write(bytes)}};currentTab()?.view?.requestFocus()}
  return railCommands()+listOf(
   newSessionCmd,
   cmd("Host verwijderen","ssh.host.delete","Host",enabled={mode=="hosts"&&selectedHostObj()!=null}){selectedHostObj()?.let{deleteHost(it)}},
   cmd("Vastzetten in app-balk","ssh.host.pin.dock","Host",enabled={currentHost()!=null}){currentHost()?.let{host.pinToDock(DockItem.ssh(it.id,it.label))}},
   cmd("Vastzetten in System","ssh.host.pin.system","Host",enabled={currentHost()!=null}){currentHost()?.let{PinStore(context).add(DockItem.ssh(it.id,it.label))}},
   cmd("Installeer sleutel op host","ssh.key.install","Host",enabled={currentHost()?.let{h->h.keyId.isNotBlank()&&keys.key(h.keyId)!=null}==true}){currentHost()?.let{installKey(it)}},
   cmd("Hostsleutel vergeten","ssh.host.forget","Host",enabled={currentHost()!=null}){currentHost()?.let{forgetHostKey(it)}},
   cmd("Sleutels beheren","ssh.keys.view","Sleutels",KeyEvent.KEYCODE_K,"Ctrl+K",checked={mode=="keys"}){show("keys")},
   cmd("Nieuwe sleutel","ssh.key.new","Sleutels",KeyEvent.KEYCODE_G,"Ctrl+G"){generateKey()},
   cmd("Sleutel importeren","ssh.key.import","Sleutels",KeyEvent.KEYCODE_I,"Ctrl+I"){importKey()},
   cmd("Sleutel hernoemen","ssh.key.rename","Sleutels",enabled={mode=="keys"&&keys.key(selectedKey)!=null}){keys.key(selectedKey)?.let{renameKey(it)}},
   cmd("Sleutel verwijderen","ssh.key.delete","Sleutels",enabled={mode=="keys"&&keys.key(selectedKey)!=null}){keys.key(selectedKey)?.let{deleteKey(it)}},
   cmd("Vingerafdruk tonen","ssh.key.fingerprint","Sleutels",enabled={keyForCopy()!=null}){keyForCopy()?.let{showFingerprint(it)}},
   send("Stuur Esc","ssh.send.esc",byteArrayOf(27)),
   send("Stuur Ctrl+C","ssh.send.ctrlc",byteArrayOf(3)),
   send("Stuur Ctrl+D","ssh.send.ctrld",byteArrayOf(4)),
   send("Stuur Ctrl+Z","ssh.send.ctrlz",byteArrayOf(26)),
   send("Stuur Tab","ssh.send.tab",byteArrayOf(9)),
   cmd("Plakken","ssh.paste","Terminal",shortcut="Ctrl+Shift+V",enabled=term){currentTab()?.view?.paste()},
   cmd("Kleurenschema kiezen","ssh.scheme.pick","Terminal",KeyEvent.KEYCODE_K,"Ctrl+Shift+K",shift=true,menuPath=listOf("Kleuren")){pickScheme()},
   cmd("Kleurenschema's beheren","ssh.scheme.manage","Terminal",menuPath=listOf("Kleuren")){manageSchemes()},
   cmd("Kleurenschema importeren","ssh.scheme.import","Terminal",menuPath=listOf("Kleuren")){importScheme{manageSchemes(it.id)}},
   fullscreenCmd,
   cmd("Inzoomen","zoom.in","Beeld",shortcut="Ctrl + / Ctrl+Fn+I",menuPath=listOf("Zoom")){zoom(1)},
   cmd("Uitzoomen","zoom.out","Beeld",shortcut="Ctrl − / Ctrl+Fn+O",menuPath=listOf("Zoom")){zoom(-1)},
   cmd("Zoom 100%","zoom.reset","Beeld",shortcut="Ctrl 0",menuPath=listOf("Zoom")){zoom(0)},
   cmd("Lettergrootte als standaard","ssh.font.default","Beeld",menuPath=listOf("Zoom"),enabled={currentTab()!=null}){currentTab()?.let{hosts.setDefaultFontSize(it.view.fontSize)}},
   cmd("Volgende sessie","ssh.tab.next","Beeld",enabled={tabs.size>0}){cycle(1)},
   cmd("Vorige sessie","ssh.tab.prev","Beeld",enabled={tabs.size>0}){cycle(-1)},
  )+tabCommands()
 }
 /** Session tabs only: Hosts and Sleutels live in the rail and the menu. */
 internal fun tabCommands():List<EpocCommand> = tabs.map{s->cmd(SshSessionLogic.tabLabel(s.host,s.title,number=s.number),"ssh.tab.${s.id}","Beeld",checked={mode==s.id}){show(s.id)}}
 override fun statusText():CharSequence = currentTab()?.let{"${it.host.target} · ${Ui.text(it.state)} · ${SshFontSize.label(it.view.fontSize,it.view.columns(),it.view.rows())}"}?:"${hosts.hosts().size} hosts · ${keys.keys().size} "+t("sleutels","keys")

 // ---- views -----------------------------------------------------------------------------
 private fun cycle(d:Int){val order=listOf("hosts","keys")+tabs.map{it.id};show(order[(order.indexOf(mode)+d+order.size)%order.size])}
 fun show(next:String){
  mode=next;val tab=currentTab()
  if(tab==null)setFullscreen(false) else SshPalette.apply(null,tab.view.scheme?:SshSchemes.system())
  refresh();tab?.view?.requestFocus()
 }
 internal fun mode()=mode
 internal fun sessionIds()=tabs.map{it.id}
 private fun refresh(){
  val intendedHost=selectedHost
  toolbar.removeAllViews()
  val row=LinearLayout(context).apply{gravity=Gravity.CENTER_VERTICAL}
  if(tabs.isEmpty())row.addView(TextView(context).apply{textUi{t("Geen open sessies · Enter verbindt met de gekozen host","No open sessions · Enter connects to the selected host")};textSize=12f;setPadding(dp(10),0,dp(10),0);UiStyle.watch(this,"ssh-empty-tabs"){setTextColor(UiStyle.current().muted)}},LayoutParams(-2,-2))
  tabCommands().forEach{c->row.addView(NativeToolbar.selector(context,c){"›_ "+c.label}.apply{setSingleLine(true);ellipsize=android.text.TextUtils.TruncateAt.END;maxWidth=dp(300)},LayoutParams(-2,-1))}
  toolbar.addView(HorizontalScrollView(context).apply{isHorizontalScrollBarEnabled=false;addView(row)},LayoutParams(-1,-1))
  listZoom.visibility=if(currentTab()==null)VISIBLE else GONE
  hostPanel.visibility=if(mode=="hosts")VISIBLE else GONE;keyPanel.visibility=if(mode=="keys")VISIBLE else GONE
  tabs.forEach{it.view.visibility=if(it.id==mode)VISIBLE else GONE}
  if(mode=="hosts"){selectedHost=intendedHost;renderHosts()};if(mode=="keys")renderKeys()
  NativeToolbar.refresh(toolbar);(parent?.parent as? View)?.let{NativeToolbar.refresh(it)}
 }
 private fun header(vararg cols:Pair<String,Float>)=LinearLayout(context).apply{setPadding(dp(10),dp(6),dp(10),dp(6));cols.forEach{(s,w)->addView(TextView(context).apply{textUi(s);textSize=13f;setTypeface(null,android.graphics.Typeface.BOLD);UiStyle.bindText(this)},LayoutParams(0,-2,w))};UiStyle.watch(this,"ssh-header"){setBackgroundColor(UiStyle.current().surface)}}
 private fun tableRow(id:String,selected:Boolean,cells:List<Pair<String,Float>>,onFocus:()->Unit,onEnter:()->Unit):LinearLayout = LinearLayout(context).apply{
  tag=id;isFocusable=true;isFocusableInTouchMode=true;setPadding(dp(10),dp(8),dp(10),dp(8));descriptionUi(cells.first().first)
  val labels=cells.map{(s,w)->TextView(context).apply{text=s;textSize=15f;setSingleLine(true);ellipsize=android.text.TextUtils.TruncateAt.END}.also{addView(it,LayoutParams(0,-2,w))}}
  fun paint(){val th=UiStyle.current();val on=hasFocus()||isFocused;setBackgroundColor(if(on)th.selection else th.paper);labels.forEachIndexed{i,l->l.setTextColor(if(on)th.selectionInk else if(i==0)th.ink else th.muted)}}
  UiStyle.watch(this,"ssh-row"){paint()}
  setOnFocusChangeListener{_,f->paint();if(f)onFocus()}
  setOnClickListener{if(isFocused)onEnter()else requestFocus()}
  setOnKeyListener{_,code,e->if(e.action==KeyEvent.ACTION_DOWN&&(code==KeyEvent.KEYCODE_ENTER||code==KeyEvent.KEYCODE_DPAD_CENTER)){onEnter();true}else false}
  if(selected)post{requestFocus()}
 }
 private fun ago(ms:Long)=if(ms<=0)"—" else Ui.dateTime(ms)
 private fun renderHosts(){
  val intendedSelection=selectedHost;hostPanel.removeAllViews();selectedHost=intendedSelection;hostPanel.addView(header(t("Naam","Name") to 3f,"user@host" to 4f,t("Laatst gebruikt","Last used") to 3f))
  val list=hosts.ordered()
  if(list.isEmpty()){hostPanel.addView(TextView(context).apply{textUi{t("Nog geen hosts. Ctrl+N voegt er een toe; Ctrl+G maakt een sleutel.","No hosts yet. Ctrl+N adds one; Ctrl+G creates a key.")};setPadding(dp(12),dp(16),dp(12),dp(12));UiStyle.bindText(this)});return}
  if(list.none{it.id==selectedHost})selectedHost=list.first().id
  val rows=LinearLayout(context).apply{orientation=VERTICAL}
  list.forEach{h->rows.addView(tableRow(h.id,h.id==selectedHost,listOf(h.label to 3f,h.target to 4f,ago(h.lastUsed) to 3f),{selectedHost=h.id},{connect(h.id)}))}
  hostPanel.addView(ScrollView(context).apply{addView(rows)},LayoutParams(-1,0,1f))
  // Focus follows the host id, not the row index: Android may hand focus to whatever row sits at the old
  // index (and its onFocus would overwrite selectedHost) before the per-row post runs.
  val target=selectedHost;rows.post{if(mode=="hosts")rows.findViewWithTag<View>(target)?.let{selectedHost=target;if(!it.isFocused)it.requestFocus()}}
 }
 private fun renderKeys(){
  keyPanel.removeAllViews();keyPanel.addView(header(t("Naam","Name") to 3f,t("Type","Type") to 2f,t("Vingerafdruk","Fingerprint") to 5f,"Hosts" to 1f))
  val list=keys.keys()
  if(list.isEmpty()){keyPanel.addView(TextView(context).apply{textUi{t("Geen sleutels. Ctrl+G maakt een ed25519-sleutel, Ctrl+I importeert er een.","No keys. Ctrl+G creates an ed25519 key, Ctrl+I imports one.")};setPadding(dp(12),dp(16),dp(12),dp(12));UiStyle.bindText(this)});return}
  if(list.none{it.id==selectedKey})selectedKey=list.first().id
  val rows=LinearLayout(context).apply{orientation=VERTICAL}
  list.forEach{k->rows.addView(tableRow(k.id,k.id==selectedKey,listOf((if(k.needsPassphrase)"🔒 " else "")+k.name to 3f,k.type.removePrefix("ssh-") to 2f,k.fingerprint to 5f,hosts.usingKey(k.id).size.toString() to 1f),{selectedKey=k.id},{copyPublic(k)}))}
  keyPanel.addView(ScrollView(context).apply{addView(rows)},LayoutParams(-1,0,1f))
 }
 private fun toast(s:String){Toast.makeText(context,s,Toast.LENGTH_SHORT).showUi()}
 private var zoomToast:Toast?=null
 /** One toast for repeated zoom steps instead of a queue. */
 private fun zoomToast(s:String){zoomToast?.cancel();zoomToast=Toast.makeText(context,s,Toast.LENGTH_SHORT).also{it.showUi()}}

 // ---- sessions --------------------------------------------------------------------------
 /** Opens a new session tab. [reuse] (pins, openTarget): switch to a live session for the host instead, the
  *  current tab first. The host list and "Nieuwe sessie naar deze host" never reuse. */
 fun connect(hostId:String,reuse:Boolean=false){
  if(reuse)SshSessionLogic.reuse(tabs.filter{it.state !in listOf("Verbroken","Mislukt")}.map{it.id to it.host.id},mode,hostId)?.let{show(it);return}
  val h=hosts.host(hostId)?:run{host.error(t("Host bestaat niet meer","Host no longer exists"));return}
  hosts.touch(h.id)
  val view=SshTerminalView(context)
  val tab=SshSessionTab("s"+System.nanoTime().toString(36),h,view,SshSessionLogic.nextNumber(tabs.filter{it.host.id==h.id}.map{it.number}));tabs+=tab
  body.addView(view,FrameLayout.LayoutParams(-1,-1))
  view.scheme=schemeFor(h);view.fullscreen={toggleFullscreen()}
  view.fontSize=SshFontSize.resolve(h.fontSize,hosts.defaultFontSize())
  view.zoomKey={zoom(it)};view.pinched={size,done->if(done){saveFontSize(tab,size);zoomToast(zoomLabel(tab))}}
  // A failed session keeps its error on screen; Enter there reconnects.
  view.send={b->if(tab.connection==null&&tab.state=="Mislukt"){if(b.size==1&&b[0]==13.toByte())main.post{reconnect(tab)}}else tab.writer.execute{tab.connection?.write(b)}}
  view.resized={c,r->tab.writer.execute{tab.connection?.resize(c,r)}}
  view.titleChanged={s->if(s.isNotBlank()){tab.title=s.take(120);refresh()}}
  show(tab.id)
  status(tab,"Verbinden met ${h.target}…\r\n")
  worker.execute{
   val c=SshConnection(h,known,keys,hosts,prompts)
   try{
    c.connect(view.columns().takeIf{it>0}?:80,view.rows().takeIf{it>0}?:24)
    tab.connection=c;if(!tab.open)return@execute
    main.post{tab.state="Verbonden";refresh();if(view.columns()>0)tab.writer.execute{c.resize(view.columns(),view.rows())}}
    val buf=ByteArray(8192);val input=c.input
    while(true){val n=input.read(buf);if(n<0)break;val copy=buf.copyOf(n);main.post{view.append(copy,n)}}
    main.post{tab.state="Verbroken";if(tab.open){close(tab);toast(t("Verbinding met ${h.label} gesloten","Connection to ${h.label} closed"))}}
   }catch(e:Exception){
    main.post{tab.state="Mislukt";status(tab,"\r\n[${t("fout","error")}: ${e.message?:e.javaClass.simpleName}]\r\n[${t("Enter verbindt opnieuw · Verbreken sluit","Enter reconnects · Disconnect closes")}]\r\n");refresh()}
   }finally{c.close()}
  }
 }
 private fun status(tab:SshSessionTab,text:String){val b=text.toByteArray();tab.view.post{tab.view.append(b,b.size)}}
 private fun close(tab:SshSessionTab){
  val next=SshSessionLogic.afterClose(tabs.map{it.id},tab.id,mode)
  selectedHost=SshSessionLogic.hostAfterClose(next,tab.host.id,selectedHost)
  tab.open=false;tab.connection?.let{c->worker.execute{c.close()}};tab.writer.shutdown();tabs.remove(tab);body.removeView(tab.view);show(next)
 }
 private fun reconnect(tab:SshSessionTab){if(tabs.contains(tab)){close(tab);connect(tab.host.id)}}

 // ---- zoom ----------------------------------------------------------------------------
 /** d: +1 / -1 step, 0 reset. In a session: terminal font size, remembered per host (reset = global default); else the table zoom. */
 fun zoom(d:Int){
  val tab=currentTab()
  if(tab==null){if(d==0)listZoom.setZoom(1f) else listZoom.step(d);return}
  val size=if(d==0)hosts.defaultFontSize() else SshFontSize.step(tab.view.fontSize,d)
  tab.view.fontSize=size;saveFontSize(tab,if(d==0)0 else size);zoomToast(zoomLabel(tab))
 }
 private fun zoomLabel(tab:SshSessionTab)=SshFontSize.label(tab.view.fontSize,tab.view.columns(),tab.view.rows())
 private fun saveFontSize(tab:SshSessionTab,size:Int){hosts.host(tab.host.id)?.let{if(it.fontSize!=size)hosts.save(it.copy(fontSize=size))}}

 // ---- fullscreen ------------------------------------------------------------------------
 private fun shell():EpocShell? = generateSequence(parent){it.parent}.filterIsInstance<EpocShell>().firstOrNull()
 fun isFullscreen()=shell()?.isImmersive()==true
 fun toggleFullscreen(){setFullscreen(!isFullscreen()&&currentTab()!=null)}
 private fun setFullscreen(on:Boolean){val s=shell()?:return;if(s.isImmersive()!=on)s.setImmersive(on);currentTab()?.view?.requestFocus()}

 /** Blocking UI prompts used from the connection thread. */
 private fun <T> ask(build:((T)->Unit)->Unit):T?{
  if(Looper.myLooper()==Looper.getMainLooper())return null
  val latch=CountDownLatch(1);var out:T?=null
  main.post{build{value->out=value;latch.countDown()}};latch.await();return out
 }
 private val prompts=object:SshPrompts{
  override fun confirmHostKey(host:SshHost,check:SshKnownHosts.Check):Boolean = ask<Boolean>{done->
   when(check){
    is SshKnownHosts.Check.Unknown->EpocDialogBuilder(context).titleUi{t("Onbekende host","Unknown host")}.messageUi{"${host.host}:${host.port}\n\n${check.fingerprint}\n\n"+t("Controleer de vingerafdruk. Vertrouwen en onthouden?","Check the fingerprint. Trust and remember?")}.negativeUi("Annuleren"){_,_->done(false)}.positiveUi("Vertrouwen"){_,_->done(true)}.setOnCancelListener{done(false)}.showUi()
    is SshKnownHosts.Check.Changed->EpocDialogBuilder(context).titleUi{t("Hostsleutel gewijzigd!","Host key changed!")}.messageUi{"${host.host}:${host.port}\n\n"+t("Verwacht","Expected")+": ${check.previous}\n"+t("Ontvangen","Received")+": ${check.fingerprint}\n\n"+t("Verbinding geweigerd. Kies ‘Hostsleutel vergeten’ als de wijziging klopt.","Connection refused. Choose ‘Forget host key’ if the change is expected.")}.positiveUi("OK"){_,_->done(false)}.setOnCancelListener{done(false)}.showUi()
    else->done(true)
   }
  }==true
  override fun password(host:SshHost):CharArray? = ask<CharArray?>{done->secretDialog(t("Wachtwoord voor ${host.target}","Password for ${host.target}"),t("Wachtwoord onthouden (versleuteld)","Remember password (encrypted)"),false){value,remember->if(value!=null&&remember)hosts.setPassword(host.id,value);done(value)}}
  override fun passphrase(key:SshKey):CharArray? = ask<CharArray?>{done->secretDialog(t("Wachtwoordzin voor sleutel ‘${key.name}’","Passphrase for key ‘${key.name}’"),t("Onthouden voor deze sessie","Remember for this session"),true){value,remember->if(value!=null&&remember)SshSessionSecrets.remember(key.id,value);done(value)}}
 }
 private fun secretDialog(title:String,rememberLabel:String,rememberDefault:Boolean,done:(CharArray?,Boolean)->Unit){
  val panel=LinearLayout(context).apply{orientation=VERTICAL;setPadding(dp(16),dp(4),dp(16),0)}
  val field=EditText(context).apply{inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD;setSingleLine(true);UiStyle.bindText(this)}
  val remember=CheckBox(context).apply{text=rememberLabel;isChecked=rememberDefault}
  panel.addView(field);panel.addView(remember)
  var answered=false
  val d=EpocDialogBuilder(context).setTitle(title).setView(panel).negativeUi("Annuleren"){_,_->answered=true;done(null,false)}.positiveUi("OK"){_,_->answered=true;done(field.text.toString().toCharArray(),remember.isChecked)}.setOnDismissListener{if(!answered){answered=true;done(null,false)}}.createUi()
  d.showUi();field.requestFocus();d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
  field.setOnEditorActionListener{_,_,_->d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();true}
 }

 // ---- hosts -----------------------------------------------------------------------------
 private fun labeled(panel:LinearLayout,label:String,view:View){panel.addView(TextView(context).apply{textUi(label);textSize=12f;UiStyle.bindText(this)});panel.addView(view)}
 private fun field(value:String,type:Int=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)=EditText(context).apply{setText(value);inputType=type;setSingleLine(true);UiStyle.bindText(this)}
 fun editHost(existing:SshHost?){
  val panel=LinearLayout(context).apply{orientation=VERTICAL;setPadding(dp(16),dp(4),dp(16),0)}
  val name=field(existing?.name?:"",InputType.TYPE_CLASS_TEXT);val address=field(existing?.host?:"");val port=field((existing?.port?:22).toString(),InputType.TYPE_CLASS_NUMBER);val user=field(existing?.user?:"")
  val authLabels=arrayOf(t("Sleutel","Key"),t("Wachtwoord","Password"),t("Sleutel, dan wachtwoord","Key, then password"))
  val auth=Spinner(context).apply{adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,authLabels);setSelection(SshHost.AUTHS.indexOf(existing?.auth?:"key").coerceAtLeast(0))}
  val keyList=keys.keys()
  val key=Spinner(context).apply{adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,listOf(t("(geen sleutel)","(no key)"))+keyList.map{"${it.name} · ${it.type.removePrefix("ssh-")}"});setSelection(keyList.indexOfFirst{it.id==(if((existing?.auth?:"key")=="password")existing?.keyId else SshSessionLogic.defaultKey(keyList,existing?.keyId))}+1)}
  // Switching to key auth with no key chosen picks the host's or most recent key (device QA defect 3).
  auth.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onItemSelected(p:AdapterView<*>?,v:View?,i:Int,id:Long){if(SshHost.AUTHS.getOrNull(i)!="password"&&key.selectedItemPosition==0)key.setSelection(keyList.indexOfFirst{it.id==SshSessionLogic.defaultKey(keyList,existing?.keyId)}+1)};override fun onNothingSelected(p:AdapterView<*>?){}}
  val schemeList=schemes.all()
  val scheme=Spinner(context).apply{adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,listOf(t("(standaard: ${schemes.resolve("").name})","(default: ${schemes.resolve("").name})"))+schemeList.map{it.name});setSelection(schemeList.indexOfFirst{it.id==existing?.scheme}+1)}
  val password=field("",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply{hint=if(existing?.hasPassword==true)t("(opgeslagen; leeg laten om te bewaren)","(saved; leave empty to keep)") else t("(optioneel; anders gevraagd)","(optional; asked otherwise)")}
  val startup=field(existing?.startup?:"",InputType.TYPE_CLASS_TEXT)
  labeled(panel,"Naam",name);labeled(panel,"Host",address);labeled(panel,"Poort",port);labeled(panel,"Gebruiker",user);labeled(panel,"Aanmelden",auth);labeled(panel,"Sleutel",key);labeled(panel,"Wachtwoord",password);labeled(panel,"Startcommando",startup);labeled(panel,"Kleurenschema",scheme)
  val scroll=ScrollView(context).apply{addView(panel)}
  val d=EpocDialogBuilder(context).titleUi(if(existing==null)"Nieuwe host" else "Host bewerken").setView(scroll).negativeUi("Annuleren",null).positiveUi("Opslaan",null).createUi()
  d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
   val p=port.text.toString().toIntOrNull()
   val authValue=SshHost.AUTHS[auth.selectedItemPosition.coerceIn(0,2)];val keyId=keyList.getOrNull(key.selectedItemPosition-1)?.id?:""
   when{
    address.text.isBlank()->address.error=t("Verplicht","Required")
    user.text.isBlank()->user.error=t("Verplicht","Required")
    p==null||p !in 1..65535->port.error="1–65535"
    authValue!="password"&&keyId.isEmpty()&&keyList.isNotEmpty()->toast(t("Kies een sleutel of ‘Wachtwoord’","Pick a key or ‘Password’"))
    else->{
     val h=SshHost(existing?.id?:SshHost.newId(),name.text.toString().trim(),address.text.toString().trim(),p,user.text.toString().trim(),if(keyId.isEmpty()&&authValue!="password")"password" else authValue,keyId,startup.text.toString(),existing?.lastUsed?:0,fontSize=existing?.fontSize?:0,scheme=schemeList.getOrNull(scheme.selectedItemPosition-1)?.id?:"")
     hosts.save(h);if(password.text.isNotEmpty())hosts.setPassword(h.id,password.text.toString().toCharArray())
     selectedHost=h.id;d.dismiss();applySchemes();show(if(currentTab()!=null)mode else "hosts")
    }
   }
  }}
  d.showUi();name.requestFocus()
 }
 private fun deleteHost(h:SshHost){EpocDialogBuilder(context).titleUi{t("Host ‘${h.label}’ verwijderen?","Delete host ‘${h.label}’?")}.messageUi{t("Opgeslagen wachtwoord en snelkoppelingen worden ook verwijderd. Sleutels blijven bewaard.","The saved password and shortcuts are removed too. Keys are kept.")}.negativeUi("Nee",null).positiveUi("Ja"){_,_->hosts.remove(h.id);DockStore(context).remove("ssh:${h.id}");PinStore(context).remove("ssh:${h.id}");refresh()}.showUi()}
 private fun forgetHostKey(h:SshHost){EpocDialogBuilder(context).titleUi{t("Hostsleutel vergeten?","Forget host key?")}.messageUi{t("Bij de volgende verbinding wordt de vingerafdruk opnieuw gevraagd.","The fingerprint will be asked again on the next connection.")}.negativeUi("Nee",null).positiveUi("Ja"){_,_->known.forget(h.host,h.port)}.showUi()}
 private fun installKey(h:SshHost){
  val key=keys.key(h.keyId)?:return
  EpocDialogBuilder(context).titleUi{t("Sleutel installeren op ${h.target}?","Install key on ${h.target}?")}.messageUi{t("Meldt eenmalig aan met wachtwoord en voegt ‘${key.name}’ toe aan ~/.ssh/authorized_keys.","Signs in once with the password and appends ‘${key.name}’ to ~/.ssh/authorized_keys.")}.negativeUi("Annuleren",null).positiveUi("Installeren"){_,_->
   val progressKey="ssh-install:"+java.util.UUID.randomUUID().toString();EpocNotifications.progress(context,progressKey,t("Sleutel installeren…","Installing key…"),app="SSH")
   worker.execute{try{SshConnection.installKey(h,key,known,hosts,prompts);main.post{EpocNotifications.completeProgress(context,progressKey,app="SSH");if(h.auth=="password")hosts.save(h.copy(auth="key+password"));refresh()}}catch(e:Exception){main.post{EpocNotifications.completeProgress(context,progressKey,app="SSH");host.error(e.message?:e.javaClass.simpleName)}}}
  }.showUi()
 }

 // ---- keys ------------------------------------------------------------------------------
 private fun copyPublic(k:SshKey){context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ssh public key",k.publicKey))}
 private fun showFingerprint(k:SshKey){EpocDialogBuilder(context).setTitle(k.name).setMessage("${k.type}\n${k.fingerprint}\n\n${k.publicKey}").negativeUi("Sluiten",null).positiveUi("Kopiëren"){_,_->copyPublic(k)}.showUi()}
 private fun generateKey(){
  val panel=LinearLayout(context).apply{orientation=VERTICAL;setPadding(dp(16),dp(4),dp(16),0)}
  val name=field("pocket-office",InputType.TYPE_CLASS_TEXT)
  val type=Spinner(context).apply{adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,arrayOf("ed25519","RSA-4096"))}
  val pass=field("",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD);val again=field("",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
  labeled(panel,"Naam",name);labeled(panel,"Type",type);labeled(panel,"Wachtwoordzin (optioneel)",pass);labeled(panel,"Herhaal wachtwoordzin",again)
  val d=EpocDialogBuilder(context).titleUi("Nieuwe sleutel").setView(panel).negativeUi("Annuleren",null).positiveUi("Maken",null).createUi()
  d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
   if(pass.text.toString()!=again.text.toString()){again.error=t("Komt niet overeen","Does not match");return@setOnClickListener}
   d.dismiss();val progressKey="ssh-generate:"+java.util.UUID.randomUUID().toString();EpocNotifications.progress(context,progressKey,t("Sleutel maken…","Creating key…"),app="SSH")
   val n=name.text.toString();val rsa=type.selectedItemPosition==1;val p=pass.text.toString().takeIf{it.isNotEmpty()}?.toCharArray()
   worker.execute{try{val k=keys.generate(n,if(rsa)"rsa" else "ed25519",p);main.post{EpocNotifications.completeProgress(context,progressKey,app="SSH");if(mode=="keys"){selectedKey=k.id;refresh()};copyPublic(k)}}catch(e:Exception){main.post{EpocNotifications.completeProgress(context,progressKey,app="SSH");host.error(e.message?:e.javaClass.simpleName)}}}
  }}
  d.showUi();name.requestFocus()
 }
 private fun importKey(){
  val panel=LinearLayout(context).apply{orientation=VERTICAL;setPadding(dp(16),dp(4),dp(16),0)}
  val name=field("",InputType.TYPE_CLASS_TEXT)
  val text=EditText(context).apply{inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;minLines=4;maxLines=8;textSize=11f;typeface=android.graphics.Typeface.MONOSPACE;hint="-----BEGIN OPENSSH PRIVATE KEY-----";UiStyle.bindText(this)}
  val pass=field("",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
  val file=Button(context).apply{textUi("Uit bestand…");isAllCaps=false;setOnClickListener{SshFilePicker.pick(host){s->if(s==null)toast(t("Geen bestand gelezen","No file read")) else text.setText(s)}}}
  labeled(panel,"Naam",name);labeled(panel,"Privésleutel (plakken)",text);panel.addView(file);labeled(panel,"Wachtwoordzin (indien versleuteld)",pass)
  val d=EpocDialogBuilder(context).titleUi("Sleutel importeren").setView(ScrollView(context).apply{addView(panel)}).negativeUi("Annuleren",null).positiveUi("Importeren",null).createUi()
  d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
   val raw=text.text.toString();val p=pass.text.toString().takeIf{it.isNotEmpty()}?.toCharArray()
   if(raw.contains("PUBLIC KEY")||raw.trim().startsWith("ssh-")){text.error=t("Dit is een publieke sleutel; plak de privésleutel","This is a public key; paste the private key");return@setOnClickListener}
   worker.execute{try{val k=keys.import(name.text.toString().ifBlank{"geïmporteerd"},raw,p);main.post{d.dismiss();text.setText("");selectedKey=k.id;show("keys")}}catch(e:Exception){main.post{(if(e.message?.contains("wachtwoordzin")==true)pass else text).error=e.message?:t("Sleutel niet leesbaar","Key not readable")}}}
  }}
  d.setOnDismissListener{text.setText("")}
  d.showUi();text.requestFocus()
 }
 private fun renameKey(k:SshKey){
  val f=field(k.name,InputType.TYPE_CLASS_TEXT)
  EpocDialogBuilder(context).titleUi("Sleutel hernoemen").setView(FrameLayout(context).apply{setPadding(dp(16),dp(4),dp(16),0);addView(f)}).negativeUi("Annuleren",null).positiveUi("OK"){_,_->keys.rename(k.id,f.text.toString());refresh()}.showUi()
 }
 private fun deleteKey(k:SshKey){
  val users=hosts.usingKey(k.id)
  val msg=if(users.isEmpty())t("De privésleutel wordt definitief gewist.","The private key is erased permanently.") else t("In gebruik door: ","Used by: ")+users.joinToString(", "){it.label}+"\n\n"+t("Deze hosts vallen terug op wachtwoord. De privésleutel wordt definitief gewist.","These hosts fall back to password. The private key is erased permanently.")
  EpocDialogBuilder(context).titleUi{t("Sleutel ‘${k.name}’ verwijderen?","Delete key ‘${k.name}’?")}.messageUi{msg}.negativeUi("Nee",null).positiveUi("Verwijderen"){_,_->keys.delete(k.id,hosts,confirmed=true);SshSessionSecrets.forget(k.id);selectedKey="";refresh()}.showUi()
 }

 // ---- colour schemes --------------------------------------------------------------------
 private fun schemeFor(h:SshHost)=schemes.resolve(hosts.host(h.id)?.scheme?:h.scheme)
 /** Re-resolves every open session (host override, else the global default) after a change. */
 private fun applySchemes(){tabs.forEach{it.view.scheme=schemeFor(it.host)};currentTab()?.let{SshPalette.apply(null,it.view.scheme?:SshSchemes.system())}}
 private fun schemeList(builtInMark:Boolean)=ListView(context).apply{choiceMode=ListView.CHOICE_MODE_SINGLE;isFocusable=true;itemsCanFocus=false;if(builtInMark)tag="ssh-scheme-list"}
 private fun onPick(list:ListView,picked:(Int)->Unit){
  list.setOnItemClickListener{_,_,i,_->list.setItemChecked(i,true);picked(i)}
  list.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onItemSelected(p:AdapterView<*>?,v:View?,i:Int,id:Long){list.setItemChecked(i,true);picked(i)};override fun onNothingSelected(p:AdapterView<*>?){}}
 }
 private fun schemeLabel(s:SshScheme)=if(s.builtIn)s.name else s.name+" · "+t("eigen","custom")
 /** Picker with live preview (dialog swatches and the open session). Scope: global default, or an override for the current host. */
 /** [selectId]: scheme to highlight first (from the manager's "Kiezen"); null starts on the current choice. */
 fun pickScheme(selectId:String?=null){
  val h=currentHost()?.let{hosts.host(it.id)?:it}
  val tab=currentTab();val original=tab?.view?.scheme
  val all=schemes.all()
  var hostScope=h?.scheme?.isNotBlank()==true
  var entries=listOf<SshScheme?>()
  val preview=SshSchemePreview(context)
  val list=schemeList(false)
  fun shown(s:SshScheme?)=s?:schemes.resolve("")
  fun previewAt(i:Int){val s=shown(entries.getOrNull(i));preview.scheme=s;tab?.view?.scheme=s}
  var wanted=selectId
  fun fill(){
   entries=(if(hostScope)listOf<SshScheme?>(null) else emptyList())+all
   val current=wanted?.takeIf{id->entries.any{it?.id==id}}?:if(hostScope)h?.scheme?.takeIf{it.isNotBlank()} else schemes.defaultId()
   wanted=null
   list.adapter=ArrayAdapter(context,android.R.layout.simple_list_item_single_choice,entries.map{e->e?.let{schemeLabel(it)}?:t("Standaard volgen (${shown(null).name})","Follow default (${shown(null).name})")})
   val idx=entries.indexOfFirst{it?.id==current}.coerceAtLeast(0)
   list.setItemChecked(idx,true);list.setSelection(idx);previewAt(idx)
  }
  onPick(list){previewAt(it)}
  val panel=LinearLayout(context).apply{orientation=VERTICAL;setPadding(dp(16),dp(4),dp(16),0)}
  if(h!=null){
   val scope=Spinner(context).apply{adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,listOf(t("Standaard voor alle hosts","Default for all hosts"),t("Alleen ‘${h.label}’","Only ‘${h.label}’")));setSelection(if(hostScope)1 else 0)}
   scope.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onItemSelected(p:AdapterView<*>?,v:View?,i:Int,id:Long){if((i==1)!=hostScope){hostScope=i==1;fill()}};override fun onNothingSelected(p:AdapterView<*>?){}}
   labeled(panel,"Toepassen op",scope)
  }
  // Device QA: in the short landscape dialog the unscrolled panel squeezed the preview and clipped its two 8-swatch
  // ANSI rows. Same layout as the manager now: a shorter list and a scrolling panel, so the preview keeps its full height.
  panel.addView(list,LinearLayout.LayoutParams(-1,dp(132)));panel.addView(preview,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
  fill()
  var applied=false
  fun restore(){if(!applied)tab?.view?.scheme=original}
  val d=EpocDialogBuilder(context).titleUi("Kleurenschema").setView(ScrollView(context).apply{isFillViewport=true;addView(panel)}).negativeUi("Annuleren"){_,_->restore()}.neutralUi("Beheren"){_,_->restore();manageSchemes()}.positiveUi("Toepassen"){_,_->
   applied=true;val s=entries.getOrNull(list.checkedItemPosition)
   if(hostScope&&h!=null)hosts.host(h.id)?.let{hosts.save(it.copy(scheme=s?.id?:""))} else schemes.setDefault(s?.id?:SshSchemes.SYSTEM)
   applySchemes();toast(t("Kleurenschema: ${shown(s).name}","Colour scheme: ${shown(s).name}"))
  }.setOnCancelListener{restore()}.createUi()
  d.showUi();list.requestFocus()
 }
 /** Built-ins are read-only: duplicate one to edit it. User schemes can be edited and deleted. */
 fun manageSchemes(selectId:String?=null){
  var all=listOf<SshScheme>()
  val preview=SshSchemePreview(context)
  val list=schemeList(true)
  fun current()=all.getOrNull(list.checkedItemPosition)
  fun button(label:String,action:()->Unit)=Button(context).apply{textUi(label);isAllCaps=false;textSize=12f;setSingleLine(true);ellipsize=android.text.TextUtils.TruncateAt.END;minHeight=dp(40);minimumHeight=dp(40);setPadding(dp(4),0,dp(4),0);setOnClickListener{action()}}
  lateinit var edit:Button;lateinit var delete:Button
  fun sync(){val s=current();preview.scheme=s?:SshSchemes.system();edit.isEnabled=s?.builtIn==false;delete.isEnabled=s?.builtIn==false}
  fun fill(id:String?){
   all=schemes.all()
   list.adapter=ArrayAdapter(context,android.R.layout.simple_list_item_single_choice,all.map{if(it.builtIn)it.name+" · "+t("ingebouwd","built-in") else it.name})
   val idx=all.indexOfFirst{it.id==id}.let{if(it<0)all.indexOfFirst{s->s.id==schemes.defaultId()}.coerceAtLeast(0) else it}
   list.setItemChecked(idx,true);list.setSelection(idx);sync()
  }
  onPick(list){sync()}
  val duplicate=button("Dupliceren"){current()?.let{src->schemes.duplicate(src.id)?.let{copy->fill(copy.id);editScheme(copy){fill(it.id)}}}}
  edit=button("Bewerken"){current()?.takeIf{!it.builtIn}?.let{editScheme(it){s->fill(s.id)}}}
  delete=button("Verwijderen"){current()?.takeIf{!it.builtIn}?.let{s->
   EpocDialogBuilder(context).titleUi{t("Schema ‘${s.name}’ verwijderen?","Delete scheme ‘${s.name}’?")}.messageUi{t("Hosts die dit schema gebruiken volgen weer de standaard.","Hosts using this scheme follow the default again.")}.negativeUi("Nee",null).positiveUi("Verwijderen"){_,_->
    schemes.delete(s.id);hosts.hosts().filter{it.scheme==s.id}.forEach{hosts.save(it.copy(scheme=""))};applySchemes();fill(null)
   }.showUi()}}
  val importButton=button("Importeren"){importScheme{s->fill(s.id)}}
  // Device QA: in the short landscape dialog the unscrolled panel squashed this row into thin bars.
  // The row now has a fixed 40dp height and the panel scrolls instead.
  val buttons=LinearLayout(context).apply{gravity=Gravity.CENTER_VERTICAL;listOf(duplicate,edit,delete,importButton).forEach{b->addView(b,LinearLayout.LayoutParams(0,dp(40),1f).apply{marginEnd=dp(4)})}}
  val panel=LinearLayout(context).apply{orientation=VERTICAL;setPadding(dp(16),dp(4),dp(16),0)}
  panel.addView(list,LinearLayout.LayoutParams(-1,dp(132)));panel.addView(buttons,LinearLayout.LayoutParams(-1,dp(40)).apply{topMargin=dp(6)});panel.addView(preview,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
  fill(selectId)
  // "Kiezen" opens the picker on the scheme highlighted here, not on the old choice.
  val d=EpocDialogBuilder(context).titleUi("Kleurenschema's").setView(ScrollView(context).apply{isFillViewport=true;addView(panel)}).negativeUi("Sluiten",null).positiveUi("Kiezen"){_,_->val id=current()?.id;main.post{pickScheme(id)}}.createUi()
  d.showUi();list.requestFocus()
 }
 /** Hex editor for a user scheme: 16 ANSI colours, foreground, background and cursor, with live preview. */
 private fun editScheme(s:SshScheme,done:(SshScheme)->Unit){
  if(s.builtIn)return
  val preview=SshSchemePreview(context).apply{scheme=s}
  val name=field(s.name,InputType.TYPE_CLASS_TEXT)
  val rows=LinearLayout(context).apply{orientation=VERTICAL}
  val swatches=mutableListOf<View>()
  val fields=s.palette().mapIndexed{i,c->
   val swatch=View(context).apply{setBackgroundColor(0xff000000.toInt() or c)};swatches+=swatch
   val f=field(SshSchemes.hex(c)).apply{typeface=android.graphics.Typeface.MONOSPACE;textSize=13f;filters=arrayOf(android.text.InputFilter.LengthFilter(7))}
   rows.addView(LinearLayout(context).apply{gravity=Gravity.CENTER_VERTICAL
    addView(swatch,LinearLayout.LayoutParams(dp(18),dp(18)).apply{rightMargin=dp(8)})
    addView(TextView(context).apply{textUi(SshSchemes.SLOTS[i]);textSize=13f;UiStyle.bindText(this)},LinearLayout.LayoutParams(0,-2,1f))
    addView(f,LinearLayout.LayoutParams(dp(110),-2))
   })
   f
  }
  fun build():SshScheme?{val cs=fields.map{SshSchemes.color(it.text.toString())};if(cs.any{it==null})return null;val c=cs.map{it!!};return s.copy(name=name.text.toString().trim().ifBlank{s.name},ansi=c.take(16),foreground=c[16],background=c[17],cursor=c[18])}
  fields.forEachIndexed{i,f->f.addTextChangedListener(object:android.text.TextWatcher{
   override fun beforeTextChanged(a:CharSequence?,b:Int,c:Int,d:Int){};override fun onTextChanged(a:CharSequence?,b:Int,c:Int,d:Int){}
   override fun afterTextChanged(e:android.text.Editable?){val c=SshSchemes.color(e?.toString());if(c!=null){swatches[i].setBackgroundColor(0xff000000.toInt() or c);f.error=null};build()?.let{preview.scheme=it}}
  })}
  val panel=LinearLayout(context).apply{orientation=VERTICAL;setPadding(dp(16),dp(4),dp(16),0)}
  labeled(panel,"Naam",name);panel.addView(preview,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4);bottomMargin=dp(4)})
  panel.addView(ScrollView(context).apply{addView(rows)},LinearLayout.LayoutParams(-1,dp(200)))
  val d=EpocDialogBuilder(context).titleUi("Kleurenschema bewerken").setView(panel).negativeUi("Annuleren",null).positiveUi("Opslaan",null).createUi()
  d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
   val bad=fields.firstOrNull{SshSchemes.color(it.text.toString())==null}
   if(bad!=null){bad.error="#rrggbb";bad.requestFocus();return@setOnClickListener}
   val saved=schemes.save(build()!!);applySchemes();d.dismiss();done(saved)
  }}
  d.showUi();name.requestFocus()
 }
 /** iTerm2 .itermcolors, Windows Terminal JSON (one scheme, a list, or settings.json "schemes"), or Xresources/base16 key=value; pasted or from a file. */
 fun importScheme(done:(SshScheme)->Unit){
  val panel=LinearLayout(context).apply{orientation=VERTICAL;setPadding(dp(16),dp(4),dp(16),0)}
  val name=field("",InputType.TYPE_CLASS_TEXT).apply{hint=t("(uit het bestand)","(from the file)")}
  val text=EditText(context).apply{inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;minLines=4;maxLines=8;textSize=11f;typeface=android.graphics.Typeface.MONOSPACE;hint="*.background: #1e1e2e";UiStyle.bindText(this)}
  val file=Button(context).apply{textUi("Uit bestand…");isAllCaps=false;setOnClickListener{SshFilePicker.pick(host){s->if(s==null)toast(t("Geen bestand gelezen","No file read")) else text.setText(s)}}}
  labeled(panel,"Naam",name);labeled(panel,"iTerm2 (.itermcolors), Windows Terminal (JSON) of Xresources/base16",text);panel.addView(file)
  val d=EpocDialogBuilder(context).titleUi("Kleurenschema importeren").setView(ScrollView(context).apply{addView(panel)}).negativeUi("Annuleren",null).positiveUi("Importeren",null).createUi()
  d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
   try{
    val parsed=SshSchemes.parse(text.text.toString(),name.text.toString().ifBlank{t("Geïmporteerd","Imported")})
    val n=name.text.toString().trim()
    val saved=parsed.map{schemes.save(if(n.isNotEmpty()&&parsed.size==1)it.copy(name=n) else it)}
    toast(t("${saved.size} kleurenschema('s) geïmporteerd","${saved.size} colour scheme(s) imported"));d.dismiss();done(saved.first())
   }catch(e:Exception){text.error=e.message?:t("Niet leesbaar","Not readable")}
  }}
  d.showUi();text.requestFocus()
 }
}
