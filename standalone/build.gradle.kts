plugins {
    id("application")
    id("com.gradleup.shadow")
}

dependencies {
    implementation(project(":core:agent"))

    // the standalone agent has no server to borrow these from, so they are bundled
    implementation("io.netty:netty-handler:4.1.118.Final")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.slf4j:slf4j-api:2.0.16")
    implementation("org.slf4j:slf4j-simple:2.0.16")
}

application {
    mainClass.set("hosting.play.agent.standalone.StandaloneAgent")
}

tasks.processResources {
    val properties = mapOf("version" to project.version)
    inputs.properties(properties)

    filesMatching("playhosting-standalone.properties") {
        expand(properties)
    }
}

tasks.jar {
    enabled = false
}

tasks.shadowJar {
    archiveBaseName.set("playhosting-standalone")
    archiveClassifier.set("")
    mergeServiceFiles()
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
