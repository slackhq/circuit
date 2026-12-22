// Copyright (C) 2023 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
  alias(libs.plugins.agp.kmp)
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.plugin.parcelize)
  alias(libs.plugins.compose)
  id("circuit.base")
}

@OptIn(ExperimentalKotlinGradlePluginApi::class)
parcelize { implicitlyAddParcelableSupertype.set(true) }

kotlin {
  // region KMP Targets
  android {
    namespace = "com.slack.circuit.internal.test"
  }
  jvm()
  iosArm64()
  iosSimulatorArm64()
  macosArm64()
  js {
    outputModuleName = "internal-test-utils"
    browser()
    binaries.executable()
  }
  @OptIn(ExperimentalWasmDsl::class)
  wasmJs {
    outputModuleName = "internal-test-utils"
    browser()
    binaries.executable()
  }
  // endregion

  @OptIn(ExperimentalKotlinGradlePluginApi::class)
  applyDefaultHierarchyTemplate {
    common {
      group("browserCommon") {
        withJs()
        withWasmJs()
      }
    }
  }

  sourceSets {
    commonMain {
      dependencies {
        api(libs.compose.runtime)
        api(libs.compose.foundation)
        api(libs.coroutines)
        api(projects.backstack)
        api(projects.circuitFoundation)
        api(libs.compose.ui)
        implementation(libs.lifecycle.viewModel.compose)
      }
    }
  }

  compilerOptions { optIn.add("kotlinx.coroutines.ExperimentalCoroutinesApi") }
}
