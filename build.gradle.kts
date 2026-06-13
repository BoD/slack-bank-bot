import com.bmuschko.gradle.docker.tasks.image.DockerBuildImage
import com.bmuschko.gradle.docker.tasks.image.Dockerfile
import com.bmuschko.gradle.docker.tasks.image.Dockerfile.CopyFileInstruction

plugins {
  alias(libs.plugins.kotlin.jvm)
  id("application")
  alias(libs.plugins.dockerJavaApplication)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.sqlDelight)
  alias(libs.plugins.tapmoc)
}

group = "org.jraf"
version = "1.0.0"

application {
  mainClass.set("MainKt")
}

dependencies {
  implementation(libs.kotlinx.coroutines.jdk9)

  // Ktor
  implementation(libs.ktor.client.core)
  implementation(libs.ktor.client.contentNegotiation)
  implementation(libs.ktor.client.auth)
  implementation(libs.ktor.client.logging)
  implementation(libs.ktor.serialization.kotlinxJson)
  implementation(libs.ktor.client.okhttp)

  implementation(libs.kotlinx.serialization.json)

  // Slack
  implementation(libs.klibslack)

  // GoCardless
  implementation(libs.klibgocardless)

  // Logging
  implementation(libs.klibnanolog)

  // CLI
  implementation(libs.kotlinx.cli)

  // Date time
  implementation(libs.kotlinx.datetime)

  // SQLDelight
  implementation(libs.sqlDelight.driver)

  // Initial CSV import, no longer used
//   implementation("org.jetbrains.kotlinx:dataframe:1.0.0-Beta5")
//  implementation(libs.openai)

  // Google Sheets
  implementation(libs.google.apiClient)
  implementation(libs.google.oauthClient)
  implementation(libs.google.apiServicesSheets)
}

sqldelight {
  databases {
    register("InternalDatabase") {
      packageName.set("org.jraf.slackbankbot.database.internal")
      generateAsync.set(true)
      schemaOutputDirectory.set(file("src/main/sqldelight/schema"))
    }
  }
}

docker {
  javaApplication {
    // Use OpenJ9 instead of the default one
    baseImage.set("adoptopenjdk/openjdk11-openj9:x86_64-ubuntu-jre-11.0.26_4_openj9-0.49.0")
    maintainer.set("BoD <BoD@JRAF.org>")
    ports.set(emptyList())
    images.add("bodlulu/${rootProject.name}:latest")
    jvmArgs.set(listOf("-Xms16m", "-Xmx128m"))
  }
  registryCredentials {
    username.set(System.getenv("DOCKER_USERNAME"))
    password.set(System.getenv("DOCKER_PASSWORD"))
  }
}

tasks.withType<DockerBuildImage> {
  platform.set("linux/amd64")
}

tasks.withType<Dockerfile> {
  // Move the COPY instructions to the end
  // See https://github.com/bmuschko/gradle-docker-plugin/issues/1093
  instructions.set(
    instructions.get().sortedBy { instruction ->
      if (instruction.keyword == CopyFileInstruction.KEYWORD) 1 else 0
    }
  )
}

tapmoc {
  java(11)
  kotlin(libs.versions.kotlin.get())
  checkDependencies()
}

// `./gradlew refreshVersions` to update dependencies
// `DOCKER_USERNAME=<your docker hub login> DOCKER_PASSWORD=<your docker hub password> ./gradlew dockerPushImage` to build and push the image
