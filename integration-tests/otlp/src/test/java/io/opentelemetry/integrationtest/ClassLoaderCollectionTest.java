/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.integrationtest;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.common.testing.GcFinalization;
import java.io.File;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class ClassLoaderCollectionTest {

  private static final String APP_CLASS_NAME =
      "io.opentelemetry.integrationtest.ClassLoaderCollectionApp";

  @Test
  @Timeout(60)
  void applicationClassLoaderIsCollectedAfterExportAndShutdown() throws Exception {
    URL[] classpath = classpathUrls();
    AtomicReference<WeakReference<ClassLoader>> loaderReference = new AtomicReference<>();
    AtomicReference<Throwable> appFailure = new AtomicReference<>();
    CountDownLatch appFinished = new CountDownLatch(1);
    CountDownLatch releaseThread = new CountDownLatch(1);

    // The exporting thread must be owned by the test, not by the application class loader. It stays
    // alive after the export completes so that any thread-local state it holds outlives the
    // application class loader.
    Thread exportingThread =
        new Thread(
            () -> {
              try {
                loaderReference.set(runApp(classpath));
              } catch (Throwable t) {
                appFailure.set(t);
              } finally {
                appFinished.countDown();
              }
              awaitUninterruptibly(releaseThread);
            },
            "classloader-collection-test");

    exportingThread.start();
    try {
      assertThat(appFinished.await(30, TimeUnit.SECONDS)).isTrue();
      if (appFailure.get() != null) {
        throw new AssertionError("Application failed", appFailure.get());
      }

      // Fails while the exporting thread still retains application classes in thread-local state,
      // which is how a real application class loader would be kept alive after shutdown.
      GcFinalization.awaitClear(loaderReference.get());
    } finally {
      releaseThread.countDown();
      exportingThread.join(TimeUnit.SECONDS.toMillis(10));
    }
  }

  /**
   * Runs the application in an isolated class loader and returns a weak reference to it. Kept in a
   * separate method so the exporting thread does not hold a strong reference to the loader while it
   * waits for the test to finish.
   */
  private static WeakReference<ClassLoader> runApp(URL[] classpath) throws Exception {
    // Use the platform class loader as the parent so JDK classes resolve, while OpenTelemetry and
    // application classes are defined by the isolated loader rather than the test class loader.
    URLClassLoader appClassLoader =
        new URLClassLoader(classpath, ClassLoader.getSystemClassLoader().getParent());
    try {
      Class<?> appClass = Class.forName(APP_CLASS_NAME, true, appClassLoader);
      appClass.getMethod("run").invoke(null);
    } finally {
      appClassLoader.close();
    }
    return new WeakReference<>(appClassLoader);
  }

  private static URL[] classpathUrls() throws Exception {
    List<URL> urls = new ArrayList<>();
    for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
      if (!entry.isEmpty()) {
        urls.add(new File(entry).toURI().toURL());
      }
    }
    return urls.toArray(new URL[0]);
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    boolean interrupted = false;
    try {
      while (true) {
        try {
          latch.await();
          return;
        } catch (InterruptedException e) {
          interrupted = true;
        }
      }
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
