plugins {
    kotlin("jvm") version "1.9.22" apply false
    kotlin("plugin.serialization") version "1.9.22" apply false
}

allprojects {
    group = "com.allow2"
    version = "2.0.0-alpha.1"

    repositories {
        mavenCentral()
    }
}
