package com.geldata.driver.util;

import io.netty.handler.ssl.SslContextBuilder;
import org.jetbrains.annotations.NotNull;

import com.geldata.driver.GelConnection;
import com.geldata.driver.TLSSecurityMode;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

public class SslUtils {
    public static final X509TrustManager INSECURE_TRUST_MANAGER = new X509TrustManager() {
        public java.security.cert.X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
        public void checkClientTrusted(
                java.security.cert.X509Certificate[] certs, String authType) {
        }
        public void checkServerTrusted(
                java.security.cert.X509Certificate[] certs, String authType) {
        }
    };

    public static void initContextWithConnectionDetails(
            @NotNull SSLContext context, @NotNull GelConnection connection)
    throws KeyManagementException, CertificateException, NoSuchAlgorithmException, KeyStoreException, IOException {
        if(connection.getTLSSecurity() == TLSSecurityMode.INSECURE) {
            context.init(null, new TrustManager[] {INSECURE_TRUST_MANAGER}, null);
            return;
        }

        context.init(null, getTrustManagerFactory(connection).getTrustManagers(), null);
    }

    public static SslContextBuilder applyTrustManager(@NotNull GelConnection connection, @NotNull SslContextBuilder builder) throws GeneralSecurityException, IOException {
        if(connection.getTLSSecurity() == TLSSecurityMode.INSECURE) {
            return builder.trustManager(INSECURE_TRUST_MANAGER);
        }
        else {
            return builder.trustManager(getTrustManagerFactory(connection));
        }
    }

    /**
     * Explicitly configures TLS endpoint identification so Netty 4.1 and 4.2 behave consistently:
     * sets {@code ""} (not {@code null}, because {@code SSLEngineImpl.setSSLParameters} ignores
     * {@code null} and keeps the existing value) to clear hostname/IP SAN checks for
     * {@link TLSSecurityMode#INSECURE} and {@link TLSSecurityMode#NO_HOSTNAME_VERIFICATION}, and
     * enforces {@code "HTTPS"} for {@link TLSSecurityMode#STRICT} (and
     * {@link TLSSecurityMode#DEFAULT}, normalized to {@code STRICT}).
     */
    public static void applyEndpointIdentification(@NotNull GelConnection connection, @NotNull SSLParameters params) {
        TLSSecurityMode mode = connection.getTLSSecurity();
        if (mode == TLSSecurityMode.INSECURE || mode == TLSSecurityMode.NO_HOSTNAME_VERIFICATION) {
            params.setEndpointIdentificationAlgorithm("");
        } else {
            params.setEndpointIdentificationAlgorithm("HTTPS");
        }
    }

    public static @NotNull TrustManagerFactory getTrustManagerFactory(@NotNull GelConnection connection) throws NoSuchAlgorithmException, KeyStoreException, CertificateException, IOException {
        var authority = connection.getTLSCertificateAuthority();

        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());

        if (StringsUtil.isNullOrEmpty(authority)) {
            // use default trust store
            trustManagerFactory.init((KeyStore)null);
            //throw new ConfigurationException("TLSCertificateAuthority cannot be null when TLSSecurity is STRICT");
        }
        else {
            var cert = CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(authority.getBytes(StandardCharsets.US_ASCII)));

            var keyStore = KeyStore.getInstance(KeyStore.getDefaultType());

            keyStore.load(null, null);
            keyStore.setCertificateEntry("server", cert);

            trustManagerFactory.init(keyStore);
        }

        return trustManagerFactory;
    }
}
