plugins {
  id("otel.java-conventions")
  id("otel.publish-conventions")

//  id("otel.animalsniffer-conventions")
}

description = "OpenTelemetry - ThreadContext SDK"
otelJava.moduleName.set("sdk.threadcontext")
otelJava.minJavaVersionSupported.set(JavaVersion.VERSION_25)

dependencies {
  api(project(":sdk:common"))
  api(project(":sdk:trace"))
}

tasks.named<JavaCompile>("compileJava") {
  options.release.set(null as Int?)
  options.compilerArgs.add("--source")
  options.compilerArgs.add("25")
  options.compilerArgs.add("--target")
  options.compilerArgs.add("25")
  options.compilerArgs.add("--add-exports")
  options.compilerArgs.add("java.base/jdk.internal.misc=ALL-UNNAMED")
}

tasks.named<JavaCompile>("compileTestJava") {
  options.release.set(null as Int?)
  options.compilerArgs.add("--source")
  options.compilerArgs.add("25")
  options.compilerArgs.add("--target")
  options.compilerArgs.add("25")
  options.compilerArgs.add("--add-exports")
  options.compilerArgs.add("java.base/jdk.internal.misc=ALL-UNNAMED")
}

tasks.withType<Test> {
  jvmArgs("--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
}

tasks.withType<Javadoc>().configureEach {
  // gradle's javadoc wiring doesn't play nice with 25 or panama
  exclude("io/opentelemetry/sdk/threadcontext/ThreadContextPublisher.java")
}
