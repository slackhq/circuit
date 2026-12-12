// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
  alias(libs.plugins.agp.kmp)
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.compose)
  id("circuit.base")
  id("circuit.publish")
}

kotlin {
  // region KMP Targets
  android {
    namespace = "com.slack.circuit.subcircuit.test"
    withHostTest { isReturnDefaultValues = true }
  }
  jvm()
  iosArm64()
  iosSimulatorArm64()
  macosArm64()
  // The subcircuit test compilation already uses circuitx-subcircuit-test.
  val webModuleName = "circuitx-subcircuit-testing"
  js {
    outputModuleName = webModuleName
    browser()
    binaries.executable()
  }
  @OptIn(ExperimentalWasmDsl::class)
  wasmJs {
    outputModuleName = webModuleName
    browser()
    binaries.executable()
  }
  // endregion

  @OptIn(ExperimentalKotlinGradlePluginApi::class) applyDefaultHierarchyTemplate()

  sourceSets {
    commonMain {
      dependencies {
        api(projects.circuitx.subcircuit)
        api(libs.coroutines)
        api(libs.coroutines.test)
        api(libs.kotlin.test)
        api(libs.turbine)
        implementation(libs.molecule.runtime)
        implementation(libs.compose.runtime)
      }
    }
    commonTest {
      dependencies {
        implementation(libs.coroutines.test)
        implementation(libs.kotlin.test)
      }
    }
  }

  targets.configureEach {
    compilations.configureEach {
      compileTaskProvider.configure {
        compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
      }
    }
  }
}
