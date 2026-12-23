/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GlobalOpenTelemetryTest {

  @BeforeEach
  @AfterEach
  void resetGlobal() {
    GlobalOpenTelemetry.resetForTest();
  }

  @Test
  void resetForTest_releasesClassLoaderOfSetCaller() throws Exception {
    WeakReference<ClassLoader> callerClassLoader = setFromDisposableClassLoader();
    assertThat(GlobalOpenTelemetry.isSet()).isTrue();

    GlobalOpenTelemetry.resetForTest();

    for (int i = 0; i < 50 && callerClassLoader.get() != null; i++) {
      System.gc();
      Thread.sleep(20);
    }
    assertThat(callerClassLoader.get()).isNull();
  }

  private static WeakReference<ClassLoader> setFromDisposableClassLoader() throws Exception {
    URL testClasses = SetCaller.class.getProtectionDomain().getCodeSource().getLocation();
    try (URLClassLoader classLoader = new SetCallerClassLoader(testClasses)) {
      Class<?> caller = classLoader.loadClass(SetCaller.class.getName());
      assertThat(caller.getClassLoader()).isSameAs(classLoader);
      ((Runnable) caller.getDeclaredConstructor().newInstance()).run();
      return new WeakReference<>(classLoader);
    }
  }

  public static class SetCaller implements Runnable {
    @Override
    public void run() {
      GlobalOpenTelemetry.set(OpenTelemetry.noop());
    }
  }

  private static class SetCallerClassLoader extends URLClassLoader {
    SetCallerClassLoader(URL testClasses) {
      super(new URL[] {testClasses}, GlobalOpenTelemetryTest.class.getClassLoader());
    }

    @Override
    public Class<?> loadClass(String name) throws ClassNotFoundException {
      return name.equals(SetCaller.class.getName()) ? findClass(name) : super.loadClass(name);
    }
  }
}
