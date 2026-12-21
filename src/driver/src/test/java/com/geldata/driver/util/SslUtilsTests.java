package com.geldata.driver.util;

import com.geldata.driver.GelConnection;
import com.geldata.driver.TLSSecurityMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.net.ssl.SSLParameters;

import static org.assertj.core.api.Assertions.assertThat;

class SslUtilsTests {
    @ParameterizedTest
    @EnumSource(value = TLSSecurityMode.class, names = {"INSECURE", "NO_HOSTNAME_VERIFICATION"})
    void disablesEndpointIdentificationWhenHostVerificationIsDisabled(TLSSecurityMode mode) throws Exception {
        GelConnection connection = GelConnection.builder()
            .withHost("localhost")
            .withTLSSecurity(mode)
            .build();
        SSLParameters params = new SSLParameters();
        // Simulate Netty 4.2 setting HTTPS endpoint verification by default on newEngine().
        params.setEndpointIdentificationAlgorithm("HTTPS");

        SslUtils.applyEndpointIdentification(connection, params);

        // Must be empty string (not null) so SSLEngineImpl.setSSLParameters clears an existing "HTTPS".
        assertThat(params.getEndpointIdentificationAlgorithm()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = TLSSecurityMode.class, names = {"STRICT", "DEFAULT"})
    void enforcesHttpsEndpointIdentificationWhenStrictOrDefault(TLSSecurityMode mode) throws Exception {
        GelConnection connection = GelConnection.builder()
            .withHost("localhost")
            .withTLSSecurity(mode)
            .build();
        SSLParameters params = new SSLParameters();

        SslUtils.applyEndpointIdentification(connection, params);

        assertThat(params.getEndpointIdentificationAlgorithm()).isEqualTo("HTTPS");
    }

    @Test
    void enforcesHttpsEndpointIdentificationWhenModeUnset() throws Exception {
        GelConnection connection = GelConnection.builder()
            .withHost("localhost")
            .build();
        SSLParameters params = new SSLParameters();

        SslUtils.applyEndpointIdentification(connection, params);

        assertThat(params.getEndpointIdentificationAlgorithm()).isEqualTo("HTTPS");
    }
}
