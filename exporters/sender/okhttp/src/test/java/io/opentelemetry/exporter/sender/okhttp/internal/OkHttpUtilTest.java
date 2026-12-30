/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.sender.okhttp.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ThreadPoolExecutor;
import javax.net.SocketFactory;
import okhttp3.Dispatcher;
import org.junit.jupiter.api.Test;

class OkHttpUtilTest {
  private static final int EXPECTED_MAX_REQUESTS =
      Math.max(Runtime.getRuntime().availableProcessors(), 5);

  @Test
  void newDispatcher_isBounded() {
    Dispatcher dispatcher = OkHttpUtil.newDispatcher();

    try {
      assertThat(dispatcher.getMaxRequests()).isEqualTo(EXPECTED_MAX_REQUESTS);
      assertThat(dispatcher.getMaxRequestsPerHost()).isEqualTo(5);
      assertThat(dispatcher.executorService())
          .asInstanceOf(type(ThreadPoolExecutor.class))
          .satisfies(executor -> {
            assertThat(executor.getMaximumPoolSize()).isEqualTo(EXPECTED_MAX_REQUESTS);
            assertThat(executor.getRejectedExecutionHandler())
                .isInstanceOf(ThreadPoolExecutor.AbortPolicy.class);
          });
    } finally {
      dispatcher.executorService().shutdownNow();
    }
  }

  @Test
  void newSocketFactory_enablesTcpNoDelay() throws Exception {
    SocketFactory socketFactory = OkHttpUtil.newSocketFactory();
    try (Socket unconnected = socketFactory.createSocket()) {
      assertThat(unconnected.getTcpNoDelay()).isTrue();
    }

    InetAddress loopback = InetAddress.getLoopbackAddress();
    try (ServerSocket server = new ServerSocket(0, 5, loopback)) {
      int port = server.getLocalPort();
      try (Socket s1 = socketFactory.createSocket(loopback.getHostAddress(), port);
          Socket s2 = socketFactory.createSocket(loopback.getHostAddress(), port, loopback, 0);
          Socket s3 = socketFactory.createSocket(loopback, port);
          Socket s4 = socketFactory.createSocket(loopback, port, loopback, 0)) {
        assertThat(s1.getTcpNoDelay()).isTrue();
        assertThat(s2.getTcpNoDelay()).isTrue();
        assertThat(s3.getTcpNoDelay()).isTrue();
        assertThat(s4.getTcpNoDelay()).isTrue();
      }
    }
  }
}
