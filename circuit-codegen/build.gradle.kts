// Copyright (C) 2022 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  kotlin("jvm")
  alias(libs.plugins.ksp)
  id("circuit.base")
  id("circuit.publish")
}

// KCT requires Java 17. Keep the published processor targeting Java 11.
tasks.compileTestJava { options.release.set(17) }

tasks.compileTestKotlin { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }

dependencies {
  compileOnly(libs.ksp.api)
  compileOnly(libs.anvil.annotations)
  compileOnly(libs.kotlinInject.runtime)
  compileOnly(libs.kotlinInject.anvil.runtime)
  ksp(libs.autoService.ksp)
  implementation(libs.autoService.annotations)
  implementation(libs.dagger)
  implementation(libs.kotlinpoet)
  implementation(libs.kotlinpoet.ksp)

  testImplementation(libs.compose.foundation)
  testImplementation(libs.junit)
  testImplementation(libs.kct)
  testImplementation(libs.kct.ksp)
  testImplementation(libs.kotlin.compilerEmbeddable)
  testImplementation(libs.kotlin.serializationCompilerPluginEmbeddable)
  testImplementation(libs.kotlin.test)
  testImplementation(libs.kotlinx.serialization.core)
  testImplementation(libs.ksp.api)
  testRuntimeOnly(libs.ksp.aaEmbeddable)
  testRuntimeOnly(libs.ksp.commonDeps)
  testImplementation(libs.metro)
  testImplementation(libs.truth)
  testImplementation(projects.circuitCodegenAnnotations)
  testImplementation(projects.circuitSerialization)
  testImplementation(projects.circuitRuntimePresenter)
  testImplementation(projects.circuitRuntimeScreen)
  testImplementation(projects.circuitRuntimeUi)
}
