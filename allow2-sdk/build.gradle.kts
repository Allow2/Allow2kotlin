plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    `maven-publish`
    signing
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
    withJavadocJar()
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0")
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])

            groupId = project.group.toString()
            artifactId = "allow2-sdk"
            version = project.version.toString()

            pom {
                name.set("Allow2 SDK")
                description.set("Allow2 Parental Freedom SDK for Kotlin/JVM")
                url.set("https://developer.allow2.com")

                licenses {
                    license {
                        name.set("SEE LICENSE IN LICENSE FILE")
                        url.set("https://github.com/Allow2/allow2kotlin/blob/main/LICENSE")
                    }
                }

                developers {
                    developer {
                        id.set("andrew")
                        name.set("Andrew")
                        email.set("ceo@allow2.com")
                        organization.set("Allow2 Pty Ltd")
                        organizationUrl.set("https://allow2.com")
                    }
                }

                scm {
                    connection.set("scm:git:git://github.com/Allow2/allow2kotlin.git")
                    developerConnection.set("scm:git:ssh://github.com/Allow2/allow2kotlin.git")
                    url.set("https://github.com/Allow2/allow2kotlin")
                }
            }
        }
    }

    repositories {
        maven {
            name = "OSSRH"
            val releasesUrl = uri("https://s01.oss.sonatype.org/service/local/staging/deploy/maven2/")
            val snapshotsUrl = uri("https://s01.oss.sonatype.org/content/repositories/snapshots/")
            url = if (version.toString().endsWith("SNAPSHOT")) snapshotsUrl else releasesUrl

            credentials {
                username = System.getenv("OSSRH_USERNAME") ?: ""
                password = System.getenv("OSSRH_PASSWORD") ?: ""
            }
        }
    }
}

signing {
    val signingKey = System.getenv("ORG_GRADLE_PROJECT_signingKey")
    val signingPassword = System.getenv("ORG_GRADLE_PROJECT_signingPassword")
    if (signingKey != null && signingPassword != null) {
        useInMemoryPgpKeys(signingKey, signingPassword)
    }
    sign(publishing.publications["mavenJava"])
}

tasks.withType<Sign>().configureEach {
    isRequired = System.getenv("ORG_GRADLE_PROJECT_signingKey") != null
}
