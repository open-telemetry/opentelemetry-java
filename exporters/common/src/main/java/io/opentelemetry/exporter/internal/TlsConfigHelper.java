/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.internal;

import static java.util.Objects.requireNonNull;

import com.google.auto.value.AutoValue;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import javax.annotation.Nullable;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Utility class to help with management of TLS related components. TLS config consists {@link
 * #keyManager}, {@link #trustManager}, which combine to form {@link #sslContext}. These components
 * can be configured via higher level APIs ({@link #setTrustManagerFromCerts(byte[])} and {@link
 * #setKeyManagerFromCerts(byte[], byte[])}) which parse keys in PEM format, or the lower level API
 * {@link #setSslContext(SSLContext, X509TrustManager)} in which the components are directly set,
 * but NOT both. Attempts to reconfigure components which have already been configured throw {@link
 * IllegalStateException}. Consumers access components via {@link #getKeyManager()}, {@link
 * #getTrustManager()}, {@link #getSslContext()}, or {@link #resolve()}.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
public class TlsConfigHelper {

  @Nullable private X509KeyManager keyManager;
  @Nullable private X509TrustManager trustManager;
  @Nullable private SSLContext sslContext;

  public TlsConfigHelper() {}

  /**
   * Configure the {@link X509TrustManager} from the given cert content.
   *
   * <p>Must not be called multiple times, or if {@link #setSslContext(SSLContext,
   * X509TrustManager)} has been previously called.
   *
   * @param trustedCertsPem Certificate in PEM format.
   */
  public void setTrustManagerFromCerts(byte[] trustedCertsPem) {
    if (sslContext != null) {
      throw new IllegalStateException("sslContext has been previously configured");
    }
    if (trustManager != null) {
      throw new IllegalStateException("trustManager has been previously configured");
    }

    try {
      this.trustManager = TlsUtil.trustManager(trustedCertsPem);
    } catch (SSLException e) {
      throw new IllegalStateException(
          "Error creating X509TrustManager with provided certs. Are they valid X.509 in PEM format?",
          e);
    }
  }

  /**
   * Configure the {@link X509KeyManager} from the given private key and certificate, both in PEM
   * format.
   *
   * <p>Must not be called multiple times, or if {@link #setSslContext(SSLContext,
   * X509TrustManager)} has been previously called.
   *
   * @param privateKeyPem Private key content in PEM format.
   * @param certificatePem Certificate content in PEM format.
   */
  public void setKeyManagerFromCerts(byte[] privateKeyPem, byte[] certificatePem) {
    if (keyManager != null) {
      throw new IllegalStateException("keyManager has been previously configured");
    }
    if (sslContext != null) {
      throw new IllegalStateException("sslContext has been previously configured");
    }

    try {
      keyManager = TlsUtil.keyManager(privateKeyPem, certificatePem);
    } catch (SSLException e) {
      throw new IllegalStateException(
          "Error creating X509KeyManager with provided certs. Are they valid X.509 in PEM format?",
          e);
    }
  }

  /**
   * Configure the {@link SSLContext} and {@link X509TrustManager}.
   *
   * <p>Must not be called multiple times, or if {@link #setTrustManagerFromCerts(byte[])} or {@link
   * #setKeyManagerFromCerts(byte[], byte[])} has been previously called.
   *
   * @param sslContext the SSL context.
   * @param trustManager the trust manager.
   */
  public void setSslContext(SSLContext sslContext, X509TrustManager trustManager) {
    if (this.sslContext != null || this.trustManager != null) {
      throw new IllegalStateException("sslContext or trustManager has been previously configured");
    }
    if (this.keyManager != null) {
      throw new IllegalStateException("keyManager has been previously configured");
    }
    this.trustManager = trustManager;
    this.sslContext = sslContext;
  }

  /** Get the {@link X509KeyManager}. */
  @Nullable
  public X509KeyManager getKeyManager() {
    return keyManager;
  }

  /** Get the {@link X509TrustManager}. */
  public X509TrustManager getTrustManager() {
    if (trustManager != null) {
      return trustManager;
    }
    try {
      return TlsUtil.defaultTrustManager();
    } catch (SSLException e) {
      throw new IllegalStateException("Could not build default TrustManager.", e);
    }
  }

  /** Get the {@link SSLContext}. */
  public SSLContext getSslContext() {
    return resolve().getSslContext();
  }

  /**
   * Resolve the {@link SSLContext} and {@link X509TrustManager} pair without mutating this helper's
   * configuration state.
   */
  public ResolvedTls resolve() {
    if (sslContext != null) {
      return ResolvedTls.create(sslContext, requireNonNull(trustManager, "trustManager"));
    }

    X509TrustManager resolvedTrustManager = getTrustManager();
    try {
      SSLContext resolvedSslContext = SSLContext.getInstance("TLS");
      resolvedSslContext.init(
          keyManager == null ? null : new KeyManager[] {keyManager},
          new TrustManager[] {resolvedTrustManager},
          null);
      return ResolvedTls.create(resolvedSslContext, resolvedTrustManager);
    } catch (NoSuchAlgorithmException | KeyManagementException e) {
      throw new IllegalArgumentException(e);
    }
  }

  /** Return a shallow copy of this instance. */
  public TlsConfigHelper copy() {
    TlsConfigHelper copy = new TlsConfigHelper();
    copy.keyManager = keyManager;
    copy.trustManager = trustManager;
    copy.sslContext = sslContext;
    return copy;
  }

  /**
   * Resolved {@link SSLContext} and {@link X509TrustManager} pair.
   *
   * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
   * at any time.
   */
  @AutoValue
  public abstract static class ResolvedTls {
    ResolvedTls() {}

    static ResolvedTls create(SSLContext sslContext, X509TrustManager trustManager) {
      return new AutoValue_TlsConfigHelper_ResolvedTls(sslContext, trustManager);
    }

    /** Get the {@link SSLContext}. */
    public abstract SSLContext getSslContext();

    /** Get the {@link X509TrustManager}. */
    public abstract X509TrustManager getTrustManager();
  }
}
