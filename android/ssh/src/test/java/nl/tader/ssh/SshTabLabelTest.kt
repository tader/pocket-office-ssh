package nl.tader.ssh
import org.junit.Assert.assertEquals
import org.junit.Test

class SshTabLabelTest {
 private val mac=SshHost("h1","QA Mac","127.0.0.1",2222,"example-user")
 @Test fun hostOnlyWhenTitleAddsNothing(){
  for(t in listOf("","  ","QA Mac","example-user@127.0.0.1","example-user@127.0.0.1:2222","127.0.0.1","example-user@Mac-mini:"))assertEquals(t,"QA Mac",SshSessionLogic.tabLabel(mac,t))
 }
 @Test fun titleAddsInfo(){
  assertEquals("QA Mac · ~",SshSessionLogic.tabLabel(mac,"~"))
  assertEquals("QA Mac · ~/src",SshSessionLogic.tabLabel(mac,"example-user@Mac-mini: ~/src"))
  assertEquals("QA Mac · vim notes.md",SshSessionLogic.tabLabel(mac,"vim notes.md"))
 }
 @Test fun onlyTheTitlePartIsShortened(){
  val label=SshSessionLogic.tabLabel(mac,"x".repeat(80),max=10)
  assertEquals("QA Mac · xxxxxxxxx…",label)
  val unnamed=mac.copy(name="")
  assertEquals("example-user@127.0.0.1:2222 · htop",SshSessionLogic.tabLabel(unnamed,"htop"))
 }
}
