package nl.tader.ssh
import android.content.Context
import android.util.Base64
import java.security.*
import javax.crypto.*
import javax.crypto.spec.*

/** Seals secrets at rest. Production uses a non-exportable Android Keystore AES key; nothing is ever stored in plain text. */
interface SecretBox { fun seal(plain:ByteArray):String; fun open(sealed:String):ByteArray }

/** AES-256-GCM with a key that never leaves the Android Keystore. */
class KeystoreBox(private val alias:String="pocket-office-ssh"):SecretBox {
 private fun key():SecretKey{
  val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
  (ks.getKey(alias,null) as? SecretKey)?.let{return it}
  val gen=KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
  gen.init(android.security.keystore.KeyGenParameterSpec.Builder(alias,android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
  return gen.generateKey()
 }
 override fun seal(plain:ByteArray):String{val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());return SshCrypto.pack(c.iv,c.doFinal(plain))}
 override fun open(sealed:String):ByteArray{val(iv,body)=SshCrypto.unpack(sealed);val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,iv));return c.doFinal(body)}
}

/** Software AES-GCM box; only for tests (Robolectric has no AndroidKeyStore). */
class MemoryBox(private val key:SecretKey=KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()):SecretBox {
 override fun seal(plain:ByteArray):String{val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key);return SshCrypto.pack(c.iv,c.doFinal(plain))}
 override fun open(sealed:String):ByteArray{val(iv,body)=SshCrypto.unpack(sealed);val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,iv));return c.doFinal(body)}
}

object SshCrypto {
 /** Tests replace this; production always uses the Keystore. */
 @Volatile var box:(Context)->SecretBox={KeystoreBox()}
 private var installed=false
 /** Android ships a stripped "BC" provider; sshj needs the full one for ed25519/curve25519. */
 @Synchronized fun install(){if(installed)return;Security.removeProvider("BC");Security.insertProviderAt(org.bouncycastle.jce.provider.BouncyCastleProvider(),1);installed=true}
 internal fun pack(iv:ByteArray,body:ByteArray)=b64(iv)+":"+b64(body)
 internal fun unpack(s:String):Pair<ByteArray,ByteArray>{val parts=s.split(':');require(parts.size==2);return unb64(parts[0]) to unb64(parts[1])}
 fun b64(b:ByteArray):String=Base64.encodeToString(b,Base64.NO_WRAP)
 fun unb64(s:String):ByteArray=Base64.decode(s,Base64.NO_WRAP)
 /** Optional passphrase layer for generated keys (PBKDF2-SHA256 + AES-GCM), on top of the Keystore seal. */
 fun lock(plain:ByteArray,passphrase:CharArray):String{val salt=ByteArray(16).also{SecureRandom().nextBytes(it)};val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,derive(passphrase,salt));return b64(salt)+":"+pack(c.iv,c.doFinal(plain))}
 fun unlock(locked:String,passphrase:CharArray):ByteArray{val i=locked.indexOf(':');val salt=unb64(locked.substring(0,i));val(iv,body)=unpack(locked.substring(i+1));val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,derive(passphrase,salt),GCMParameterSpec(128,iv));return c.doFinal(body)}
 private fun derive(p:CharArray,salt:ByteArray):SecretKey=SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(p,salt,120_000,256)).encoded,"AES")
 fun sha256Fingerprint(blob:ByteArray)="SHA256:"+Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(blob),Base64.NO_WRAP or Base64.NO_PADDING)
}
