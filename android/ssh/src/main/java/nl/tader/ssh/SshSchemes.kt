package nl.tader.ssh
import android.content.Context
import nl.tader.toolkit.UiStyle
import org.json.JSONArray
import org.json.JSONObject

/** A terminal colour scheme: 16 ANSI colours plus foreground, background and cursor (0xRRGGBB). */
data class SshScheme(val id:String,val name:String,val foreground:Int,val background:Int,val cursor:Int,val ansi:List<Int>,val builtIn:Boolean=false){
 init{require(ansi.size==16){"16 ANSI colours expected, got ${ansi.size}"}}
 /** 16 ANSI colours, then foreground, background, cursor. */
 fun palette():List<Int> = ansi+listOf(foreground,background,cursor)
 fun json()=JSONObject().put("id",id).put("name",name).put("foreground",SshSchemes.hex(foreground)).put("background",SshSchemes.hex(background)).put("cursor",SshSchemes.hex(cursor)).put("ansi",JSONArray(ansi.map{SshSchemes.hex(it)}))
 companion object{
  fun read(o:JSONObject):SshScheme?=try{val a=o.getJSONArray("ansi");SshScheme(o.getString("id"),o.optString("name").ifBlank{o.getString("id")},SshSchemes.color(o.getString("foreground"))!!,SshSchemes.color(o.getString("background"))!!,SshSchemes.color(o.optString("cursor",o.getString("foreground")))!!,(0 until a.length()).map{SshSchemes.color(a.getString(it))!!})}catch(_:Exception){null}
 }
}

object SshSchemes {
 const val SYSTEM="system"
 val PALETTE_SIZE=19
 /** Palette slot names in [SshScheme.palette] order, as used by the editor. */
 val SLOTS=listOf("Zwart","Rood","Groen","Geel","Blauw","Magenta","Cyaan","Wit","Helder zwart","Helder rood","Helder groen","Helder geel","Helder blauw","Helder magenta","Helder cyaan","Helder wit","Voorgrond","Achtergrond","Cursor")
 fun hex(c:Int)=String.format("#%06x",c and 0xffffff)
 /** Accepts #rgb, #rrggbb, rrggbb, 0xrrggbb, #aarrggbb (alpha dropped) and X11 rgb:r/g/b. */
 fun color(raw:String?):Int?{
  var s=raw?.trim()?.trim('"','\'')?.trim()?:return null
  if(s.startsWith("rgb:",true)){val p=s.substring(4).split('/');if(p.size!=3)return null;return try{p.map{v->val n=v.toInt(16);if(v.length==1)n*17 else if(v.length>2)n shr (4*(v.length-2)) else n}.let{(r,g,b)->(r shl 16) or (g shl 8) or b}}catch(_:Exception){null}}
  s=s.removePrefix("#").removePrefix("0x").removePrefix("0X")
  if(!s.all{it.isDigit()||it.lowercaseChar() in 'a'..'f'})return null
  return when(s.length){3->s.map{it.digitToInt(16)*17}.let{(r,g,b)->(r shl 16) or (g shl 8) or b};6->s.toInt(16);8->s.substring(2).toInt(16);else->null}
 }
 private fun s(id:String,name:String,fg:Int,bg:Int,cursor:Int,vararg ansi:Int)=SshScheme(id,name,fg,bg,cursor,ansi.toList(),builtIn=true)

 /** Upstream palettes: Catppuccin (catppuccin/alacritty), Dracula (draculatheme spec), Nord (nord-alacritty),
  *  Gruvbox (morhetz), Solarized (Ethan Schoonover's ANSI mapping). */
 val BUILT_IN:List<SshScheme> = listOf(
  s("catppuccin-latte","Catppuccin Latte",0x4c4f69,0xeff1f5,0xdc8a78, 0x5c5f77,0xd20f39,0x40a02b,0xdf8e1d,0x1e66f5,0xea76cb,0x179299,0xacb0be, 0x6c6f85,0xd20f39,0x40a02b,0xdf8e1d,0x1e66f5,0xea76cb,0x179299,0xbcc0cc),
  s("catppuccin-frappe","Catppuccin Frappé",0xc6d0f5,0x303446,0xf2d5cf, 0x51576d,0xe78284,0xa6d189,0xe5c890,0x8caaee,0xf4b8e4,0x81c8be,0xb5bfe2, 0x626880,0xe78284,0xa6d189,0xe5c890,0x8caaee,0xf4b8e4,0x81c8be,0xa5adce),
  s("catppuccin-macchiato","Catppuccin Macchiato",0xcad3f5,0x24273a,0xf4dbd6, 0x494d64,0xed8796,0xa6da95,0xeed49f,0x8aadf4,0xf5bde6,0x8bd5ca,0xb8c0e0, 0x5b6078,0xed8796,0xa6da95,0xeed49f,0x8aadf4,0xf5bde6,0x8bd5ca,0xa5adcb),
  s("catppuccin-mocha","Catppuccin Mocha",0xcdd6f4,0x1e1e2e,0xf5e0dc, 0x45475a,0xf38ba8,0xa6e3a1,0xf9e2af,0x89b4fa,0xf5c2e7,0x94e2d5,0xbac2de, 0x585b70,0xf38ba8,0xa6e3a1,0xf9e2af,0x89b4fa,0xf5c2e7,0x94e2d5,0xa6adc8),
  s("dracula","Dracula",0xf8f8f2,0x282a36,0xf8f8f2, 0x21222c,0xff5555,0x50fa7b,0xf1fa8c,0xbd93f9,0xff79c6,0x8be9fd,0xf8f8f2, 0x6272a4,0xff6e6e,0x69ff94,0xffffa5,0xd6acff,0xff92df,0xa4ffff,0xffffff),
  s("nord","Nord",0xd8dee9,0x2e3440,0xd8dee9, 0x3b4252,0xbf616a,0xa3be8c,0xebcb8b,0x81a1c1,0xb48ead,0x88c0d0,0xe5e9f0, 0x4c566a,0xbf616a,0xa3be8c,0xebcb8b,0x81a1c1,0xb48ead,0x8fbcbb,0xeceff4),
  s("gruvbox-dark","Gruvbox dark",0xebdbb2,0x282828,0xebdbb2, 0x282828,0xcc241d,0x98971a,0xd79921,0x458588,0xb16286,0x689d6a,0xa89984, 0x928374,0xfb4934,0xb8bb26,0xfabd2f,0x83a598,0xd3869b,0x8ec07c,0xebdbb2),
  s("gruvbox-light","Gruvbox light",0x3c3836,0xfbf1c7,0x3c3836, 0xfbf1c7,0xcc241d,0x98971a,0xd79921,0x458588,0xb16286,0x689d6a,0x7c6f64, 0x928374,0x9d0006,0x79740e,0xb57614,0x076678,0x8f3f71,0x427b58,0x3c3836),
  s("solarized-dark","Solarized dark",0x839496,0x002b36,0x93a1a1, 0x073642,0xdc322f,0x859900,0xb58900,0x268bd2,0xd33682,0x2aa198,0xeee8d5, 0x002b36,0xcb4b16,0x586e75,0x657b83,0x839496,0x6c71c4,0x93a1a1,0xfdf6e3),
  s("solarized-light","Solarized light",0x657b83,0xfdf6e3,0x586e75, 0x073642,0xdc322f,0x859900,0xb58900,0x268bd2,0xd33682,0x2aa198,0xeee8d5, 0x002b36,0xcb4b16,0x586e75,0x657b83,0x839496,0x6c71c4,0x93a1a1,0xfdf6e3),
 )
 /** 'Systeem': ink-on-paper derived from the active UiStyle, so it follows the suite style. */
 fun system():SshScheme{val t=UiStyle.current();return SshScheme(SYSTEM,"Systeem",t.ink and 0xffffff,t.paper and 0xffffff,t.ink and 0xffffff,listOf(t.ink,0xb3261e,0x2e7d32,0x8d6e00,0x1f5fa8,0x8e3a8e,0x00796b,t.muted,t.muted,0xd84a3e,0x43a047,0xb08900,0x3d7fd0,0xac5aac,0x26a69a,t.ink).map{it and 0xffffff},builtIn=true)}

 // ---- import ----------------------------------------------------------------------------
 /** Detects the format: iTerm2 .itermcolors (plist XML), Windows Terminal JSON scheme(s), or Xresources/base16 key=value. */
 fun parse(text:String,fallbackName:String="Geïmporteerd"):List<SshScheme>{
  val t=text.trimStart('﻿',' ','\n','\r','\t')
  return when{
   t.startsWith("<")||t.contains("<plist")->listOf(parseITerm(t,fallbackName))
   t.startsWith("{")||t.startsWith("[")->parseWindowsTerminal(t,fallbackName)
   else->listOf(parseKeyValue(t,fallbackName))
  }
 }
 private fun build(name:String,map:Map<String,Int>):SshScheme{
  val fg=map["foreground"]?:throw IllegalArgumentException("Geen voorgrondkleur gevonden")
  val bg=map["background"]?:throw IllegalArgumentException("Geen achtergrondkleur gevonden")
  val normal=(0..7).map{map["color$it"]?:throw IllegalArgumentException("Kleur $it ontbreekt")}
  val bright=(8..15).map{i->map["color$i"]?:normal[i-8]}
  return SshScheme(newId(),name.trim().ifBlank{"Geïmporteerd"},fg,bg,map["cursor"]?:fg,normal+bright)
 }
 fun newId()="u-"+java.util.UUID.randomUUID().toString().substring(0,8)

 fun parseITerm(xml:String,name:String):SshScheme{
  val map=mutableMapOf<String,Int>()
  Regex("<key>\\s*([^<]+?)\\s*</key>\\s*<dict>(.*?)</dict>",RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach{m->
   val key=m.groupValues[1].lowercase();val body=m.groupValues[2]
   fun part(c:String)=Regex("<key>\\s*$c Component\\s*</key>\\s*<(?:real|integer)>\\s*([^<]*)</",RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.trim()?.toDoubleOrNull()
   val r=part("Red")?:return@forEach;val g=part("Green")?:return@forEach;val b=part("Blue")?:return@forEach
   fun ch(v:Double)=Math.round(v.coerceIn(0.0,1.0)*255).toInt()
   val rgb=(ch(r) shl 16) or (ch(g) shl 8) or ch(b)
   val slot=Regex("ansi (\\d+) color").matchEntire(key)?.let{"color"+it.groupValues[1]}?:when(key){"foreground color"->"foreground";"background color"->"background";"cursor color"->"cursor";else->null}
   slot?.let{map[it]=rgb}
  }
  if(map.isEmpty())throw IllegalArgumentException("Geen iTerm2-kleuren gevonden")
  return build(name,map)
 }

 private val WT_NAMES=listOf("black","red","green","yellow","blue","purple","cyan","white")
 fun parseWindowsTerminal(json:String,name:String):List<SshScheme>{
  val objects=mutableListOf<JSONObject>()
  val t=json.trim()
  if(t.startsWith("[")){val a=JSONArray(t);for(i in 0 until a.length())a.optJSONObject(i)?.let{objects+=it}}
  else{val o=JSONObject(t);val a=o.optJSONArray("schemes");if(a!=null)for(i in 0 until a.length())a.optJSONObject(i)?.let{objects+=it} else objects+=o}
  if(objects.isEmpty())throw IllegalArgumentException("Geen Windows Terminal-schema gevonden")
  return objects.map{o->
   val map=mutableMapOf<String,Int>()
   fun put(slot:String,vararg keys:String){keys.firstNotNullOfOrNull{k->color(o.optString(k,""))}?.let{map[slot]=it}}
   put("foreground","foreground");put("background","background");put("cursor","cursorColor")
   WT_NAMES.forEachIndexed{i,n->val alt=if(n=="purple")"magenta" else n;put("color$i",n,alt);put("color${i+8}","bright"+n.replaceFirstChar{it.uppercase()},"bright"+alt.replaceFirstChar{it.uppercase()})}
   build(o.optString("name").ifBlank{name},map)
  }
 }

 /** base16 slot -> ANSI index, as base16-shell's 16-colour mapping. */
 private val BASE16=mapOf("base00" to listOf("color0","background"),"base08" to listOf("color1","color9"),"base0b" to listOf("color2","color10"),"base0a" to listOf("color3","color11"),"base0d" to listOf("color4","color12"),"base0e" to listOf("color5","color13"),"base0c" to listOf("color6","color14"),"base05" to listOf("color7","foreground","cursor"),"base03" to listOf("color8"),"base07" to listOf("color15"))
 fun parseKeyValue(text:String,name:String):SshScheme{
  val defines=mutableMapOf<String,String>()
  val map=mutableMapOf<String,Int>();var base16=mutableMapOf<String,Int>();var title=name
  text.lineSequence().map{it.trim()}.forEach{line->
   if(line.isEmpty()||line.startsWith("!")||line.startsWith("//"))return@forEach
   if(line.startsWith("#define")){val p=line.removePrefix("#define").trim().split(Regex("\\s+"),2);if(p.size==2)defines[p[0]]=p[1].trim();return@forEach}
   if(line.startsWith("#"))return@forEach
   val sep=line.indexOfAny(charArrayOf(':','='));if(sep<=0)return@forEach
   val rawKey=line.substring(0,sep).trim().trim('"');var value=line.substring(sep+1).trim().substringBefore(" #").substringBefore(" !").trim().trimEnd(',',';').trim()
   value=defines[value]?:value
   val key=rawKey.substringAfterLast('*').substringAfterLast('.').lowercase().trim()
   if(key=="scheme"||key=="name"){title=value.trim('"','\'');return@forEach}
   val c=color(value)?:return@forEach
   when{
    key.matches(Regex("color(\\d{1,2})"))->key.removePrefix("color").toInt().takeIf{it in 0..15}?.let{map["color$it"]=c}
    key.matches(Regex("base0[0-9a-f]"))->base16[key]=c
    key=="foreground"||key=="fg"->map["foreground"]=c
    key=="background"||key=="bg"->map["background"]=c
    key=="cursor"||key=="cursorcolor"||key=="cursor_color"->map["cursor"]=c
   }
  }
  if(base16.size>=8&&map.keys.none{it.startsWith("color")})BASE16.forEach{(b,slots)->base16[b]?.let{c->slots.forEach{s->map.putIfAbsent(s,c)}}}
  if(map.isEmpty())throw IllegalArgumentException("Geen kleuren herkend")
  return build(title,map)
 }
}

/** Built-ins (read-only) plus user schemes as JSON in prefs "ssh-schemes", and the global default id. */
class SshSchemeStore(context:Context){
 private val prefs=context.getSharedPreferences("ssh-schemes",Context.MODE_PRIVATE)
 fun user():List<SshScheme> = try{val a=JSONArray(prefs.getString("schemes","[]"));(0 until a.length()).mapNotNull{SshScheme.read(a.getJSONObject(it))}}catch(_:Exception){emptyList()}
 /** 'Systeem' first, then the built-ins, then user schemes by name. */
 fun all():List<SshScheme> = listOf(SshSchemes.system())+SshSchemes.BUILT_IN+user().sortedBy{it.name.lowercase()}
 fun scheme(id:String):SshScheme? = if(id==SshSchemes.SYSTEM)SshSchemes.system() else SshSchemes.BUILT_IN.firstOrNull{it.id==id}?:user().firstOrNull{it.id==id}
 fun defaultId():String = prefs.getString("default",SshSchemes.SYSTEM)!!.takeIf{scheme(it)!=null}?:SshSchemes.SYSTEM
 fun setDefault(id:String){prefs.edit().putString("default",id).apply()}
 /** Host override when it still exists, else the global default. */
 fun resolve(hostScheme:String):SshScheme = hostScheme.takeIf{it.isNotBlank()}?.let{scheme(it)}?:scheme(defaultId())?:SshSchemes.system()
 fun save(s:SshScheme):SshScheme{
  require(s.id!=SshSchemes.SYSTEM&&SshSchemes.BUILT_IN.none{it.id==s.id}){"Ingebouwde schema's zijn alleen-lezen"}
  val next=s.copy(builtIn=false);val all=user();write(if(all.any{it.id==s.id})all.map{if(it.id==s.id)next else it}else all+next);return next
 }
 fun duplicate(id:String,name:String?=null):SshScheme?{val src=scheme(id)?:return null;return save(src.copy(id=SshSchemes.newId(),name=name?:"${src.name} (kopie)",builtIn=false))}
 fun delete(id:String):Boolean{if(user().none{it.id==id})return false;write(user().filter{it.id!=id});if(prefs.getString("default",null)==id)prefs.edit().remove("default").apply();return true}
 private fun write(list:List<SshScheme>){prefs.edit().putString("schemes",JSONArray(list.map{it.json()}).toString()).apply()}
}
