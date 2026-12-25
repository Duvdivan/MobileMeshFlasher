// The flashing engines. Plain Kotlin with no Android dependency, so the protocols are tested on a PC.
plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
