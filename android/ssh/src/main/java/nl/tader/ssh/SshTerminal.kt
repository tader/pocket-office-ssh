package nl.tader.ssh
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.*
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.termux.terminal.*
import com.termux.view.TerminalRenderer
import nl.tader.toolkit.*
import java.util.Properties

/** Raw terminal keys: Esc, Ctrl-letters, Tab, arrows and Alt-combos go to the PTY, never to the suite. */
object SshKeys {
 fun ctrl(c:Int):Int? = when(c){
  in 'a'.code..'z'.code->c-'a'.code+1
  in 'A'.code..'Z'.code->c-'A'.code+1
  ' '.code,'@'.code,'2'.code->0
  '['.code,'3'.code->27
  '\\'.code,'4'.code->28
  ']'.code,'5'.code->29
  '^'.code,'6'.code->30
  '_'.code,'-'.code,'7'.code,'/'.code->31
  '?'.code,'8'.code->127
  else->null
 }
 /** [unicode] is the character the key produces without Ctrl/Alt (Shift and the Gemini Fn layer applied). */
 fun encode(keyCode:Int,unicode:Int,ctrl:Boolean,alt:Boolean,shift:Boolean,cursorApp:Boolean=false,keypadApp:Boolean=false):ByteArray? {
  var mod=0;if(ctrl)mod=mod or KeyHandler.KEYMOD_CTRL;if(alt)mod=mod or KeyHandler.KEYMOD_ALT;if(shift)mod=mod or KeyHandler.KEYMOD_SHIFT
  KeyHandler.getCode(keyCode,mod,cursorApp,keypadApp)?.let{return it.toByteArray()}
  if(unicode<=0)return null
  val code=if(ctrl)ctrl(unicode)?:return null else unicode
  val bytes=String(Character.toChars(code)).toByteArray()
  return if(alt)byteArrayOf(27)+bytes else bytes
 }
 fun encode(e:KeyEvent,cursorApp:Boolean=false,keypadApp:Boolean=false):ByteArray? {
  val plain=e.getUnicodeChar(e.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK).inv())
  return encode(e.keyCode,plain,e.isCtrlPressed,e.isAltPressed,e.isShiftPressed,cursorApp,keypadApp)
 }
}

/** Terminal zoom: font size steps in sp ("pt" in the UI), clamped to [MIN]..[MAX]. */
object SshFontSize {
 const val MIN=8;const val MAX=32;const val DEFAULT=13
 val STEPS=listOf(8,9,10,11,12,13,14,15,16,18,20,22,24,28,32)
 fun clamp(sp:Int)=sp.coerceIn(MIN,MAX)
 /** Next step up (d>0) or down (d<0) from [current]; d==0 only clamps. */
 fun step(current:Int,d:Int):Int = when{d>0->STEPS.firstOrNull{it>current}?:MAX;d<0->STEPS.lastOrNull{it<current}?:MIN;else->clamp(current)}
 fun pinch(base:Int,scale:Float)=clamp(Math.round(base*scale))
 /** Host override when set (>0), else the global default. */
 fun resolve(host:Int,default:Int)=clamp(if(host>0)host else if(default>0)default else DEFAULT)
 fun label(sp:Int,cols:Int,rows:Int)="$sp pt · $cols×$rows"
}

/** Session fullscreen keys: Alt+Enter and Alt+F (no Ctrl/Shift/Meta). They stay out of the PTY, so readline's Alt+F (forward-word) is not sent. */
object SshFullscreen {
 val KEYS=listOf(KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_F)
 fun isToggle(keyCode:Int,alt:Boolean,ctrl:Boolean=false,shift:Boolean=false,meta:Boolean=false)=alt&&!ctrl&&!shift&&!meta&&keyCode in KEYS
 fun isToggle(e:KeyEvent)=isToggle(e.keyCode,e.isAltPressed,e.isCtrlPressed,e.isShiftPressed,e.isMetaPressed)
}

/** Writes a scheme into an emulator's palette (ANSI 0–15, fg, bg, cursor); the 256-colour cube stays xterm. */
internal object SshPalette {
 fun properties(s:SshScheme)=Properties().apply{
  put("foreground",SshSchemes.hex(s.foreground));put("background",SshSchemes.hex(s.background));put("cursor",SshSchemes.hex(s.cursor))
  s.ansi.forEachIndexed{i,c->put("color$i",SshSchemes.hex(c))}
 }
 /** Also makes [s] the base that terminal resets (RIS / OSC 104) fall back to. */
 fun apply(emulator:TerminalEmulator?,s:SshScheme){
  TerminalColors.COLOR_SCHEME.updateWith(properties(s))
  val c=emulator?.mColors?.mCurrentColors?:return
  s.ansi.forEachIndexed{i,v->c[i]=0xff000000.toInt() or v}
  c[TextStyle.COLOR_INDEX_FOREGROUND]=0xff000000.toInt() or s.foreground;c[TextStyle.COLOR_INDEX_BACKGROUND]=0xff000000.toInt() or s.background;c[TextStyle.COLOR_INDEX_CURSOR]=0xff000000.toInt() or s.cursor
 }
}

/** Live preview of a scheme: a short prompt/listing sample and the 16 ANSI swatches. */
class SshSchemePreview(context:Context):View(context){
 var scheme:SshScheme=SshSchemes.system();set(v){field=v;invalidate()}
 private val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{typeface=Typeface.MONOSPACE}
 private fun dp(n:Float)=n*resources.displayMetrics.density
 override fun onMeasure(w:Int,h:Int){setMeasuredDimension(MeasureSpec.getSize(w),resolveSize(dp(108f).toInt(),h))}
 override fun onDraw(c:Canvas){
  val s=scheme;fun op(v:Int)=0xff000000.toInt() or v
  c.drawColor(op(s.background));paint.textSize=dp(12f);val lh=dp(16f);var x=dp(8f);var y=dp(16f)
  fun run(text:String,color:Int){paint.color=op(color);c.drawText(text,x,y,paint);x+=paint.measureText(text)}
  x=dp(8f);run("pi@host",s.ansi[2]);run(":",s.foreground);run("~",s.ansi[4]);run("$ ls --color",s.foreground);y+=lh
  x=dp(8f);run("docs/  ",s.ansi[12]);run("run.sh  ",s.ansi[10]);run("link@  ",s.ansi[14]);run("old.tgz",s.ansi[9]);y+=lh
  x=dp(8f);run("error: ",s.ansi[1]);run("warn ",s.ansi[3]);run("note ",s.ansi[5]);run("ok",s.ansi[6]);paint.color=op(s.cursor);c.drawRect(x+dp(4f),y-dp(11f),x+dp(11f),y+dp(3f),paint)
  val w=(width-dp(16f))/8f;val top=y+dp(10f);val sh=dp(14f)
  for(i in 0 until 16){paint.color=op(s.ansi[i]);val r=i/8;val l=dp(8f)+(i%8)*w;c.drawRect(l,top+r*(sh+dp(2f)),l+w-dp(2f),top+r*(sh+dp(2f))+sh,paint)}
 }
}

/** Bridges a remote PTY to Termux's TerminalEmulator and draws it with TerminalRenderer. */
class SshTerminalView(context:Context):View(context),EpocKeyPassthrough {
 var emulator:TerminalEmulator?=null;private set
 private val main=Handler(Looper.getMainLooper())
 private var renderer=TerminalRenderer(textPx(SshFontSize.DEFAULT),Typeface.MONOSPACE)
 /** Font size in sp; changing it rebuilds the renderer, regrids and re-sends the PTY size through [resized]. */
 var fontSize:Int=SshFontSize.DEFAULT;set(v){val n=SshFontSize.clamp(v);if(n==field)return;field=n;renderer=TerminalRenderer(textPx(n),Typeface.MONOSPACE);regrid(width,height)}
 /** Ctrl+ / Ctrl− / Ctrl 0 while focused (+1, -1, 0 = reset). */
 var zoomKey:(Int)->Unit={}
 /** Pinch: (size, finished). */
 var pinched:(Int,Boolean)->Unit={_,_->}
 private var topRow=0
 var send:(ByteArray)->Unit={}
 var resized:(Int,Int)->Unit={_,_->}
 var titleChanged:(String)->Unit={}
 var copied:(String)->Unit={}
 /** Alt+Enter / Alt+F while focused. */
 var fullscreen:()->Unit={}
 /** Colour scheme of this session; null follows 'Systeem' (the UiStyle palette). */
 var scheme:SshScheme?=null;set(v){field=v;SshPalette.apply(emulator,activeScheme());invalidate()}
 private fun activeScheme()=scheme?.takeIf{it.id!=SshSchemes.SYSTEM}?:SshSchemes.system()
 private val output=object:TerminalOutput(){
  override fun write(data:ByteArray,offset:Int,count:Int){send(data.copyOfRange(offset,offset+count))}
  override fun titleChanged(oldTitle:String?,newTitle:String?){main.post{titleChanged(newTitle?:"")}}
  override fun onCopyTextToClipboard(text:String?){text?.let{copy(it)}}
  override fun onPasteTextFromClipboard(){paste()}
  override fun onBell(){}
  override fun onColorsChanged(){invalidate()}
 }
 private val client=object:TerminalSessionClient{
  override fun onTextChanged(s:TerminalSession){};override fun onTitleChanged(s:TerminalSession){};override fun onSessionFinished(s:TerminalSession){}
  override fun onCopyTextToClipboard(s:TerminalSession,text:String?){};override fun onPasteTextFromClipboard(s:TerminalSession?){};override fun onBell(s:TerminalSession){};override fun onColorsChanged(s:TerminalSession){}
  override fun onTerminalCursorStateChange(state:Boolean){invalidate()};override fun getTerminalCursorStyle():Int?=TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
  override fun logError(t:String?,m:String?){};override fun logWarn(t:String?,m:String?){};override fun logInfo(t:String?,m:String?){};override fun logDebug(t:String?,m:String?){};override fun logVerbose(t:String?,m:String?){}
  override fun logStackTraceWithMessage(t:String?,m:String?,e:Exception?){};override fun logStackTrace(t:String?,e:Exception?){}
 }
 private val scroller=GestureDetector(context,object:GestureDetector.SimpleOnGestureListener(){
  var carry=0f
  override fun onScroll(a:MotionEvent?,b:MotionEvent,dx:Float,dy:Float):Boolean{carry+=dy;val step=renderer.fontLineSpacing.coerceAtLeast(1);val rows=(carry/step).toInt();if(rows!=0){carry-=rows*step;scrollRows(rows)};return true}
  override fun onSingleTapUp(e:MotionEvent):Boolean{requestFocus();context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this@SshTerminalView,0);return true}
 })
 init{isFocusable=true;isFocusableInTouchMode=true;UiStyle.watch(this,"ssh-terminal"){if(scheme==null||scheme?.id==SshSchemes.SYSTEM)SshPalette.apply(emulator,activeScheme());invalidate()}}
 private fun textPx(sp:Int)=(sp*resources.displayMetrics.scaledDensity).toInt()
 private val pinch=ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
  var base=0;var scale=1f
  override fun onScaleBegin(d:ScaleGestureDetector):Boolean{base=fontSize;scale=1f;return true}
  override fun onScale(d:ScaleGestureDetector):Boolean{scale*=d.scaleFactor;val n=SshFontSize.pinch(base,scale);if(n!=fontSize){fontSize=n;pinched(n,false)};return true}
  override fun onScaleEnd(d:ScaleGestureDetector){pinched(fontSize,true)}
 })
 fun columns()=emulator?.mColumns?:0
 fun rows()=emulator?.mRows?:0
 private fun grid(w:Int,h:Int)=(w/renderer.fontWidth).toInt().coerceAtLeast(4) to (h/renderer.fontLineSpacing.coerceAtLeast(1)).coerceAtLeast(2)
 override fun onSizeChanged(w:Int,h:Int,ow:Int,oh:Int){
  regrid(w,h)
 }
 private fun regrid(w:Int,h:Int){
  if(w<=0||h<=0){invalidate();return};val(cols,rows)=grid(w,h)
  val e=emulator
  if(e==null){emulator=TerminalEmulator(output,cols,rows,renderer.fontWidth.toInt(),renderer.fontLineSpacing,2000,client);SshPalette.apply(emulator,activeScheme())}
  else if(cols!=e.mColumns||rows!=e.mRows)e.resize(cols,rows,renderer.fontWidth.toInt(),renderer.fontLineSpacing)
  topRow=0;resized(cols,rows);invalidate()
 }
 /** Call on the main thread with bytes read from the remote shell. */
 fun append(bytes:ByteArray,length:Int){emulator?.append(bytes,length);topRow=0;invalidate()}
 fun scrollRows(delta:Int){val e=emulator?:return;topRow=(topRow+delta).coerceIn(-e.screen.activeTranscriptRows,0);invalidate()}
 override fun onDraw(canvas:Canvas){
  val e=emulator
  canvas.drawColor(e?.mColors?.mCurrentColors?.get(TextStyle.COLOR_INDEX_BACKGROUND)?:(0xff000000.toInt() or activeScheme().background))
  if(e==null)return
  renderer.render(e,canvas,topRow,-1,-1,-1,-1)
 }
 override fun onTouchEvent(e:MotionEvent):Boolean{pinch.onTouchEvent(e);if(!pinch.isInProgress&&e.pointerCount==1)scroller.onTouchEvent(e);return true}
 /** Everything goes to the PTY except Ctrl+Shift+letter (suite shortcuts such as Ctrl+Shift+C/S/T); Ctrl+Shift+V pastes here.
  *  Alt+Enter / Alt+F are kept too, but handled here (the suite has no Alt shortcuts): they toggle session fullscreen. */
 override fun wantsKey(e:KeyEvent):Boolean = !(e.isCtrlPressed&&e.isShiftPressed&&e.keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z&&e.keyCode!=KeyEvent.KEYCODE_V)
 override fun onKeyDown(keyCode:Int,e:KeyEvent):Boolean{
  if(keyCode==KeyEvent.KEYCODE_BACK)return super.onKeyDown(keyCode,e)
  if(e.isShiftPressed&&!e.isCtrlPressed&&keyCode==KeyEvent.KEYCODE_PAGE_UP){scrollRows(-(rows()/2).coerceAtLeast(1));return true}
  if(e.isShiftPressed&&!e.isCtrlPressed&&keyCode==KeyEvent.KEYCODE_PAGE_DOWN){scrollRows((rows()/2).coerceAtLeast(1));return true}
  if(e.isCtrlPressed&&e.isShiftPressed&&keyCode==KeyEvent.KEYCODE_V){paste();return true}
  if(SshFullscreen.isToggle(e)){if(e.repeatCount==0)fullscreen();return true}
  ZoomShortcut.resolve(e)?.let{zoomKey(it);return true}
  if(KeyEvent.isModifierKey(keyCode))return true
  val em=emulator
  val bytes=SshKeys.encode(e,em?.isCursorKeysApplicationMode==true,em?.isKeypadApplicationMode==true)?:return keyCode!=KeyEvent.KEYCODE_UNKNOWN
  topRow=0;send(bytes);return true
 }
 override fun onKeyUp(keyCode:Int,e:KeyEvent):Boolean = keyCode!=KeyEvent.KEYCODE_BACK
 override fun onKeyMultiple(keyCode:Int,count:Int,e:KeyEvent):Boolean{if(keyCode==KeyEvent.KEYCODE_UNKNOWN&&e.characters!=null){send(e.characters.toByteArray());return true};return super.onKeyMultiple(keyCode,count,e)}
 override fun onCheckIsTextEditor()=true
 override fun onCreateInputConnection(info:EditorInfo):InputConnection{
  info.inputType=InputType.TYPE_NULL;info.imeOptions=EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
  return object:BaseInputConnection(this,false){
   override fun commitText(text:CharSequence,pos:Int):Boolean{send(text.toString().replace("\n","\r").toByteArray());return true}
   override fun deleteSurroundingText(before:Int,after:Int):Boolean{repeat(before.coerceAtLeast(1)){send(byteArrayOf(127))};return true}
   override fun sendKeyEvent(event:KeyEvent):Boolean{if(event.action==KeyEvent.ACTION_DOWN)onKeyDown(event.keyCode,event);return true}
  }
 }
 fun sendText(s:String){send(s.toByteArray())}
 fun paste(){val clip=context.getSystemService(ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?:return;main.post{emulator?.paste(clip)}}
 fun copy(text:String){context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("terminal",text));copied(text)}
 fun screenText():String=emulator?.screen?.transcriptText?:""
}
