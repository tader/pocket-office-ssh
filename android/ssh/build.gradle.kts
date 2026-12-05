plugins { id("com.android.library") }
android { namespace="nl.tader.ssh"; compileSdk=36
 defaultConfig { minSdk=27;  }
 testOptions { unitTests { isIncludeAndroidResources=true; all { it.testLogging.showStandardStreams=true } } }
 compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
 packaging { resources { excludes+=setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF","META-INF/DEPENDENCIES","META-INF/LICENSE*","META-INF/NOTICE*") } }
}
// sshj, BouncyCastle (bcprov/bcpkix, MIT-style), asn-one and slf4j: Apache-2.0/MIT. Termux terminal-emulator/terminal-view: Apache-2.0 (exception to termux-app GPLv3), minSdk 21.
dependencies { implementation(project(":toolkit"));implementation("com.hierynomus:sshj:0.41.2");implementation("org.bouncycastle:bcprov-jdk18on:1.84");implementation("org.bouncycastle:bcpkix-jdk18on:1.84");implementation("com.github.termux.termux-app:terminal-view:v0.118.3");implementation("com.github.termux.termux-app:terminal-emulator:v0.118.3");testImplementation("junit:junit:4.13.2");testImplementation("org.robolectric:robolectric:4.17");testImplementation("org.apache.sshd:sshd-core:2.15.0"); }
