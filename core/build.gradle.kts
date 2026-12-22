plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(kotlin("test-junit5"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("validateSamples") {
    group = "verification"
    description = "Run the core analysis on OCR TSV files in build/validation"
    mainClass.set("com.repdf.core.validation.ValidationCliKt")
    classpath = sourceSets["main"].runtimeClasspath
    args(project.findProperty("validationDir")?.toString() ?: rootProject.file("build/validation").absolutePath)
}
