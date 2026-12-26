// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
  alias(libs.plugins.agp.kmp)
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.atomicfu)
  alias(libs.plugins.compose)
  id("circuit.base")
  id("circuit.publish")
}

kotlin {
  // region KMP Targets
  // The same targets as circuit-foundation.
  android { namespace = "com.slack.circuitx.routetracer" }
  jvm()
  iosArm64()
  iosSimulatorArm64()
  macosArm64()
  js {
    outputModuleName = property("POM_ARTIFACT_ID").toString()
    browser()
    binaries.executable()
  }
  @OptIn(ExperimentalWasmDsl::class)
  wasmJs {
    outputModuleName = property("POM_ARTIFACT_ID").toString()
    browser()
    binaries.executable()
  }
  // endregion

  @OptIn(ExperimentalKotlinGradlePluginApi::class) applyDefaultHierarchyTemplate()

  sourceSets {
    commonMain {
      dependencies {
        // StateFlow is the type of RouteTracer.current.
        api(libs.coroutines)
        api(projects.circuitFoundation)
        // Locks for the tracer state. The compiler plugin removes the dependency on JVM.
        implementation(libs.atomicfu)
      }
    }
    commonTest {
      dependencies {
        implementation(libs.coroutines.test)
        implementation(libs.kotlin.test)
      }
    }
    jvmTest {
      dependencies {
        implementation(compose.desktop.currentOs)
        implementation(libs.compose.ui.testing.junit)
        implementation(libs.junit)
        implementation(projects.internalTestUtils)
      }
    }
  }
}
