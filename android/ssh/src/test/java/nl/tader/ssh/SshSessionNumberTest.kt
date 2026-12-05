package nl.tader.ssh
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

/** Sprint3 item 1: several sessions to one host, numbered tabs, closing one keeps the others. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[27],qualifiers="land-xhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class SshSessionNumberTest {
 private lateinit var activity:EpocActivity
 @Before fun setUp(){SshCrypto.box={MemoryBox()};activity=Robolectric.buildActivity(EpocActivity::class.java).setup().visible().get();Ui.setLanguage(activity,"nl");listOf("ssh-keys","ssh-hosts","ssh-known-hosts","ssh-schemes","system-pins","chrome").forEach{activity.getSharedPreferences(it,0).edit().clear().commit()}}
 private fun all(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{all(v.getChildAt(it))}else emptyList())
 private fun idle()=Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
 private val docker=SshHost("dk","docker","192.0.2.9",22,"root")

 @Test fun numbersAreTheLowestFree(){
  assertEquals(1,SshSessionLogic.nextNumber(emptyList()))
  assertEquals(2,SshSessionLogic.nextNumber(listOf(1)))
  assertEquals(3,SshSessionLogic.nextNumber(listOf(1,2)))
  assertEquals(1,SshSessionLogic.nextNumber(listOf(2,3)))
  assertEquals(2,SshSessionLogic.nextNumber(listOf(3,1)))
 }
 @Test fun numberedLabelsKeepTheHostRules(){
  assertEquals("docker",SshSessionLogic.tabLabel(docker,"",number=1))
  assertEquals("docker (2)",SshSessionLogic.tabLabel(docker,"root@docker:",number=2))
  assertEquals("docker (2)",SshSessionLogic.tabLabel(docker,"192.0.2.9",number=2))
  assertEquals("docker (3) · /srv/containers",SshSessionLogic.tabLabel(docker,"root@docker: /srv/containers",number=3))
  assertEquals("docker (2) · xxxx…",SshSessionLogic.tabLabel(docker,"x".repeat(40),max=5,number=2))
 }
 @Test fun pinsSwitchToALiveSessionPreferringTheShownOne(){
  val live=listOf("s1" to "dk","s2" to "qa","s3" to "dk")
  assertEquals("s1",SshSessionLogic.reuse(live,"hosts","dk"))
  assertEquals("s3",SshSessionLogic.reuse(live,"s3","dk"))
  assertEquals("s2",SshSessionLogic.reuse(live,"s3","qa"))
  assertNull(SshSessionLogic.reuse(live,"s1","other"))
 }
 @Test fun closingOneOfSeveralSessionsKeepsTheOthers(){
  assertEquals("s3",SshSessionLogic.afterClose(listOf("s1","s2","s3"),"s2","s2"))
  assertEquals("s2",SshSessionLogic.afterClose(listOf("s1","s2","s3"),"s3","s3"))
  assertEquals("dk",SshSessionLogic.hostAfterClose("s3","qa","dk"))
 }
 @Test fun connectingTwiceOpensANumberedSecondTab(){
  SshHostStore(activity).save(SshHost("lo","Lo","127.0.0.1",1,"u","password"))
  activity.open(SshApp());idle()
  val ws=all(activity.window.decorView).filterIsInstance<SshWorkspace>().single()
  ws.connect("lo");idle();ws.connect("lo");idle()
  assertEquals(listOf("Lo","Lo (2)"),ws.tabCommands().map{it.label})
  val (first,second)=ws.sessionIds()
  assertEquals(second,ws.mode())
  // The menu command duplicates the shown session's host.
  ws.menuCommands().first{it.id=="ssh.session.new"}.action();idle()
  assertEquals(listOf("Lo","Lo (2)","Lo (3)"),ws.tabCommands().map{it.label})
  // Closing "Lo (2)" keeps the others and shows the neighbour; the next session takes number 2 again.
  ws.show(second);ws.menuCommands().first{it.id=="ssh.disconnect"}.action();idle()
  assertEquals(listOf("Lo","Lo (3)"),ws.tabCommands().map{it.label})
  assertEquals(ws.sessionIds()[1],ws.mode())
  ws.connect("lo");idle()
  assertEquals(listOf("Lo","Lo (3)","Lo (2)"),ws.tabCommands().map{it.label})
  assertTrue(first in ws.sessionIds())
  // Closing all of them returns to the host list with Lo focused.
  repeat(3){ws.menuCommands().first{it.id=="ssh.disconnect"}.action();idle()}
  assertEquals("hosts",ws.mode());assertTrue(ws.sessionIds().isEmpty())
  assertEquals("lo",activity.window.decorView.findFocus()?.tag)
 }
}
