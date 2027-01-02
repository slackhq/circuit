// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
import com.android.build.api.withAndroid
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi

plugins {
  alias(libs.plugins.agp.kmp)
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.compose)
  id("circuit.base")
  id("circuit.publish")
}

kotlin {
  // AndroidX Tracing publishes Android and desktop JVM variants only.
  android {
    namespace = "com.slack.circuitx.tracing"
  }
  jvm()

  @OptIn(ExperimentalKotlinGradlePluginApi::class)
  applyDefaultHierarchyTemplate {
    common {
      group("commonJvm") {
        withAndroid()
        withJvm()
      }
    }
  }

  sourceSets {
    commonMain {
      dependencies {
        api(libs.compose.runtime)
        api(projects.circuitFoundation)
      }
    }
    getByName("commonJvmMain") {
      dependencies {
        // Tracer is part of the CircuitTracing constructor.
        api(libs.androidx.tracing)
      }
    }
    jvmTest {
      dependencies {
        implementation(compose.desktop.currentOs)
        implementation(libs.androidx.tracing.wire)
        implementation(libs.compose.ui.testing.junit)
        implementation(libs.junit)
        implementation(libs.kotlin.test)
        implementation(libs.truth)
        implementation(projects.circuitx.navigation)
        implementation(projects.circuitx.overlays)
        implementation(projects.circuitx.tracingOverlays)
        implementation(projects.internalTestUtils)
      }
    }
  }
}
