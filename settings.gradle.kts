rootProject.name = "slack-bank-bot"

pluginManagement {
  repositories {
    maven("https://central.sonatype.com/repository/maven-snapshots")
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  @Suppress("UnstableApiUsage")
  repositories {
    mavenLocal()
    maven("https://central.sonatype.com/repository/maven-snapshots")
    mavenCentral()
  }
}

plugins {
  // See https://splitties.github.io/refreshVersions/
  id("de.fayard.refreshVersions").version("0.60.6")
}

