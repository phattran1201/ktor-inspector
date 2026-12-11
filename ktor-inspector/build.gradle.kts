plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.compose)
  `maven-publish`
}

group = "io.github.phattran1201"
version = "0.0.2"

android {
  namespace = "io.github.phattran1201.ktorinspector"
  compileSdk = libs.versions.compile.sdk.get().toInt()
  resourcePrefix = "ktorinspector_"
  defaultConfig {
    minSdk = libs.versions.min.sdk.get().toInt()
    consumerProguardFiles("consumer-rules.pro")
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures.compose = true
  testOptions.unitTests.all { it.useJUnitPlatform() }
  publishing { singleVariant("release") { withSourcesJar() } }
}

kotlin {
  explicitApi()
  jvmToolchain(17)
}

dependencies {
  // KtorInspector.summaries is a Flow, so coroutines is part of the public API.
  api(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.kotlinx.datetime)
  implementation(libs.androidx.core)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.foundation)
  implementation(libs.androidx.compose.material3)

  // Optional: an app brings the HTTP client it uses; the other adapter is never loaded (see consumer-rules.pro).
  compileOnly(libs.ktor.client.core)
  compileOnly(libs.okhttp)

  testImplementation(libs.ktor.client.core)
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.okhttp)
  testImplementation(libs.junit.jupiter)
  testImplementation(libs.kotlinx.coroutines.test)
  testRuntimeOnly(libs.junit.platform.launcher)
}

afterEvaluate {
  publishing {
    publications {
      register<MavenPublication>("release") {
        from(components["release"])
        artifactId = "ktor-inspector"
        pom {
          name.set("Ktor Inspector")
          description.set("In-app HTTP inspector for Android apps on Ktor or OkHttp, with a Jetpack Compose UI.")
          url.set("https://github.com/phattran1201/ktor-inspector")
          licenses {
            license {
              name.set("MIT License")
              url.set("https://opensource.org/licenses/MIT")
            }
          }
          developers {
            developer {
              id.set("phattran1201")
              url.set("https://github.com/phattran1201")
            }
          }
          scm {
            url.set("https://github.com/phattran1201/ktor-inspector")
            connection.set("scm:git:https://github.com/phattran1201/ktor-inspector.git")
          }
        }
      }
    }
  }
}
