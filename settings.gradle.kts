pluginManagement {
  repositories {
    mavenLocal()
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositories {
    mavenLocal()
    google()
    mavenCentral()
  }
  versionCatalogs {
    create("libs") {
      // The compiler plugin is compiled once per supported Kotlin release (see
      // gradle/kotlin-versions.txt): `-PkotlinVersion=<version>` swaps the Kotlin the whole build
      // uses. Without it the catalog's own `kotlin` (the oldest supported release) applies.
      providers.gradleProperty("kotlinVersion").orNull?.let { version("kotlin", it) }
    }
  }
}

rootProject.name = "expo-modules-v2"

// --- beverc --------------------------------------------------------------------------------------
// The compiler plugin is written with beverc (https://github.com/expo/beverc): `@Shape` classes
// describe the FIR declarations it generates, `@Template` functions their IR bodies. beverc is not
// published yet, so it is a git submodule built from source (`git submodule update --init`).
// :compiler-plugin compiles with beverc's compiler plugin and bundles beverc's runtime into its jar.
//
// Both builds take the Kotlin release from the same `-PkotlinVersion`, and their catalogs default to
// the same one, so the runtime beverc links against is the compiler :compiler-plugin runs in.
includeBuild("beverc") {
  dependencySubstitution {
    substitute(module("beverc:compiler-plugin")).using(project(":compiler-plugin"))
    substitute(module("beverc:beverc-runtime")).using(project(":beverc-runtime"))
  }
}

// --- The Hermes host -----------------------------------------------------------------------------
// `io.github.expo:hermes-test-environment` creates the `jsi::Runtime` everything here attaches to,
// and ships the one process-wide copy of JSI. It is not released yet, so it is resolved from
// mavenLocal out of a sibling checkout - and published from here, rather than by hand, so a plain
// `./gradlew :test-app:run` in a fresh clone works.
//
// This has to happen while settings are evaluated: by the time :api's tasks exist, Gradle already
// resolves the configurations that need the artifact. The publish is skipped unless a source file
// in the host is newer than what it last published, so it costs nothing on a normal build. Bumping
// the host's Hermes submodule is not tracked - publish it by hand for that.
//
//   -PhermesEnvDir=<path>       use a checkout somewhere else
//   -PskipHermesEnvBuild        leave mavenLocal alone and use whatever it already holds
run {
  if (providers.gradleProperty("skipHermesEnvBuild").isPresent) {
    return@run
  }

  val checkout = File(
    rootDir,
    providers.gradleProperty("hermesEnvDir").getOrElse("../hermes-tests-environment")
  )
  val launcher = File(checkout, "gradlew")
  if (!launcher.canExecute()) {
    logger.lifecycle("hermes-test-environment: no checkout at $checkout, using mavenLocal as is")
    return@run
  }

  val published = File(
    System.getProperty("user.home"),
    ".m2/repository/io/github/expo/hermes-test-environment"
  ).walkTopDown()
    .filter { it.isFile && it.name.endsWith("-native-libs.zip") }
    .maxOfOrNull { it.lastModified() }
    ?: 0L
  val newestSource = sequenceOf(
    File(checkout, "runtime/src"),
    File(checkout, "runtime/build.gradle.kts"),
    File(checkout, "gradle/libs.versions.toml"),
  ).flatMap { it.walkTopDown() }
    .filter { it.isFile }
    .maxOfOrNull { it.lastModified() }
    ?: 0L

  if (newestSource <= published) {
    return@run
  }

  logger.lifecycle("hermes-test-environment: publishing to mavenLocal from $checkout")
  val exit = ProcessBuilder(launcher.path, "--quiet", ":runtime:publishToMavenLocal")
    .directory(checkout)
    .inheritIO()
    .start()
    .waitFor()
  check(exit == 0) {
    "hermes-test-environment failed to publish (exit $exit). Fix it in $checkout, or pass " +
      "-PskipHermesEnvBuild to build against whatever mavenLocal already holds."
  }
}


include("api")
// -PskipReact leaves :react out. Configuring it makes AGP install the NDK its `ndkVersion` pins,
// which CI jobs that never build :react would otherwise download on every run.
if (!providers.gradleProperty("skipReact").isPresent) {
  include("react")
}
include("compiler-plugin")
include("gradle-plugin")

include("test-app")
include("test-support")
include("benchmark")
