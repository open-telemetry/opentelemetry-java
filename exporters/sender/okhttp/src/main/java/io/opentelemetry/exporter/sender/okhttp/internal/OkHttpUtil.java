/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.sender.okhttp.internal;

import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.impl.DaemonThreadFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.SocketFactory;
import okhttp3.Dispatcher;

/**
 * Utilities for OkHttp.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
public final class OkHttpUtil {
  private static final int DEFAULT_MAX_REQUESTS_PER_HOST = 5;

  @SuppressWarnings("NonFinalStaticField")
  private static boolean propagateContextForTestingInDispatcher = false;

  public static void setPropagateContextForTestingInDispatcher(
      boolean propagateContextForTestingInDispatcher) {
    OkHttpUtil.propagateContextForTestingInDispatcher = propagateContextForTestingInDispatcher;
  }

  /**
   * Returns a {@link Dispatcher} using daemon threads, with both the maximum number of concurrent
   * requests and the maximum size of the backing thread pool bounded to {@code
   * max(availableProcessors, 5)}, matching the bound used by {@code JdkHttpSender}.
   */
  public static Dispatcher newDispatcher() {
    int maxRequests = Math.max(Runtime.getRuntime().availableProcessors(), 5);
    Dispatcher dispatcher =
        new Dispatcher(
            new ThreadPoolExecutor(
                0,
                maxRequests,
                60,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                createThreadFactory("okhttp-dispatch")));
    dispatcher.setMaxRequests(maxRequests);
    dispatcher.setMaxRequestsPerHost(DEFAULT_MAX_REQUESTS_PER_HOST);
    return dispatcher;
  }

  private static DaemonThreadFactory createThreadFactory(String namePrefix) {
    if (propagateContextForTestingInDispatcher) {
      return DaemonThreadFactory.createWithDelegate(
          namePrefix, r -> Executors.defaultThreadFactory().newThread(Context.current().wrap(r)));
    }
    return DaemonThreadFactory.create(namePrefix);
  }

  /**
   * Returns a {@link SocketFactory} that enables {@code TCP_NODELAY} on every created socket to
   * avoid Nagle's algorithm stalling streamed bodies across Okio's 8 KiB segments, matching {@code
   * java.net.http.HttpClient} (which sets {@code TCP_NODELAY} to {@code true} by default).
   *
   * <p>OkHttp bypasses {@link SocketFactory} for {@code Proxy.Type.SOCKS} routes ({@code new
   * Socket(proxy)}), so SOCKS connections still inherit the JVM default.
   */
  static SocketFactory newSocketFactory() {
    return new TcpNoDelaySocketFactory(SocketFactory.getDefault());
  }

  private static final class TcpNoDelaySocketFactory extends SocketFactory {
    private final SocketFactory delegate;

    private TcpNoDelaySocketFactory(SocketFactory delegate) {
      this.delegate = delegate;
    }

    private static Socket configure(Socket socket) throws IOException {
      socket.setTcpNoDelay(true);
      return socket;
    }

    @Override
    public Socket createSocket() throws IOException {
      return configure(delegate.createSocket());
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
      return configure(delegate.createSocket(host, port));
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
        throws IOException {
      return configure(delegate.createSocket(host, port, localHost, localPort));
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
      return configure(delegate.createSocket(host, port));
    }

    @Override
    public Socket createSocket(
        InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
      return configure(delegate.createSocket(address, port, localAddress, localPort));
    }
  }

  private OkHttpUtil() {}
}
