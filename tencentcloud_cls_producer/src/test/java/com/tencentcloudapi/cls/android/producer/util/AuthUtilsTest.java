package com.tencentcloudapi.cls.android.producer.util;

import com.tencentcloudapi.cls.android.ClsConfigOptions;
import com.tencentcloudapi.cls.android.Credential;
import com.tencentcloudapi.cls.android.producer.AsyncProducerConfig;
import com.tencentcloudapi.cls.android.producer.common.Constants;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class AuthUtilsTest {
    private static final String UIN = "100012345678";

    @Test
    public void resolveAuthMode_followsGoSdkRules() {
        assertEquals(AuthUtils.AuthMode.WEAK, AuthUtils.resolveAuthMode("", "", UIN));
        assertEquals(AuthUtils.AuthMode.WEAK, AuthUtils.resolveAuthMode(null, null, UIN));
        // AK/SK 与 Uin 并存时以 AK/SK 为准
        assertEquals(AuthUtils.AuthMode.STRONG, AuthUtils.resolveAuthMode("id", "key", UIN));
        assertEquals(AuthUtils.AuthMode.STRONG, AuthUtils.resolveAuthMode("id", "key", ""));
        // 仅填 SecretId 且无 Uin
        assertEquals(AuthUtils.AuthMode.NONE, AuthUtils.resolveAuthMode("id", "", ""));
        // 仅填 SecretId 但有 Uin：AK/SK 不齐全，走弱鉴权
        assertEquals(AuthUtils.AuthMode.WEAK, AuthUtils.resolveAuthMode("id", "", UIN));
        assertEquals(AuthUtils.AuthMode.NONE, AuthUtils.resolveAuthMode(null, null, null));
    }

    @Test
    public void isValidUin_digitsOnlyUint64() {
        assertTrue(AuthUtils.isValidUin(UIN));
        assertTrue(AuthUtils.isValidUin("0"));
        assertTrue(AuthUtils.isValidUin("18446744073709551615"));
        assertFalse(AuthUtils.isValidUin("18446744073709551616"));
        assertFalse(AuthUtils.isValidUin("10001234567a"));
        assertFalse(AuthUtils.isValidUin("-100012345678"));
        assertFalse(AuthUtils.isValidUin(" 100012345678"));
        assertFalse(AuthUtils.isValidUin(""));
        assertFalse(AuthUtils.isValidUin(null));
    }

    @Test
    public void applyAuthHeaders_weakAuthSendsOnlyIdentityHeaders() throws Exception {
        Map<String, String> headers = baseHeaders();
        AuthUtils.AuthMode mode = AuthUtils.applyAuthHeaders("POST", "/structuredlog", params(), headers,
                "", "", "token", UIN, 300000);
        assertEquals(AuthUtils.AuthMode.WEAK, mode);
        assertEquals(Constants.AUTH_MODE_WEAK, headers.get(Constants.CONST_X_CLS_AUTH_MODE));
        assertEquals(UIN, headers.get(Constants.CONST_X_CLS_UIN));
        assertNull(headers.get(Constants.CONST_AUTHORIZATION));
        assertNull(headers.get(Constants.CONST_X_CLS_TOKEN));
    }

    @Test
    public void applyAuthHeaders_strongAuthIgnoresUin() throws Exception {
        Map<String, String> headers = baseHeaders();
        AuthUtils.AuthMode mode = AuthUtils.applyAuthHeaders("POST", "/structuredlog", params(), headers,
                "id", "key", "token", UIN, 300000);
        assertEquals(AuthUtils.AuthMode.STRONG, mode);
        assertNotNull(headers.get(Constants.CONST_AUTHORIZATION));
        assertTrue(headers.get(Constants.CONST_AUTHORIZATION).contains("q-ak=id"));
        assertEquals("token", headers.get(Constants.CONST_X_CLS_TOKEN));
        assertNull(headers.get(Constants.CONST_X_CLS_AUTH_MODE));
        assertNull(headers.get(Constants.CONST_X_CLS_UIN));
    }

    @Test
    public void applyAuthHeaders_strongAuthWithoutTokenOmitsTokenHeader() throws Exception {
        Map<String, String> headers = baseHeaders();
        AuthUtils.applyAuthHeaders("POST", "/structuredlog", params(), headers, "id", "key", "", "", 300000);
        assertNotNull(headers.get(Constants.CONST_AUTHORIZATION));
        assertNull(headers.get(Constants.CONST_X_CLS_TOKEN));
    }

    @Test
    public void clsConfigOptions_acceptsValidUinAndRejectsInvalid() {
        ClsConfigOptions options = new ClsConfigOptions("ap-guangzhou.cls.tencentcs.com", "topic",
                Credential.withUin(UIN));
        assertEquals(UIN, options.getCredential().getUin());

        try {
            new ClsConfigOptions("ap-guangzhou.cls.tencentcs.com", "topic", Credential.withUin("10001234567a"));
            fail("invalid uin should be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().startsWith("InvalidUin"));
        }
    }

    @Test
    public void explicitWeakAuthRejectsInvalidUinWithoutChangingCredential() {
        String endpoint = "cls.example.com";
        Credential credential = Credential.withUin(UIN);
        ClsConfigOptions options = new ClsConfigOptions(endpoint, "topic", credential);
        for (String invalid : new String[]{null, "", "abc", "18446744073709551616"}) {
            expectInvalidUin(() -> Credential.withUin(invalid));
            expectInvalidUin(() -> AsyncProducerConfig.withUin(null, endpoint, invalid, null));
            expectInvalidUin(() -> credential.setUin(invalid));
            assertEquals(UIN, options.getCredential().getUin());
        }
        AsyncProducerConfig asyncConfig = AsyncProducerConfig.withUin(null, endpoint, UIN, null);
        assertTrue(asyncConfig.isWeakAuth());
        assertEquals(UIN, asyncConfig.getUin());
        credential.setUin("42");
        assertEquals("42", options.getCredential().getUin());
        assertNull(new ClsConfigOptions(endpoint, "topic", new Credential()).getCredential().getUin());
    }

    @Test
    public void weakHeadersRejectInvalidUin() throws Exception {
        Map<String, String> headers = baseHeaders();
        try {
            AuthUtils.applyAuthHeaders("POST", "/structuredlog", params(), headers, "", "", "", "bad", 300000);
            fail("invalid uin should be rejected before sending");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().startsWith("InvalidUin"));
            assertNull(headers.get(Constants.CONST_X_CLS_UIN));
        }
    }

    private static void expectInvalidUin(Runnable action) {
        try {
            action.run();
            fail("invalid uin should be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().startsWith("InvalidUin"));
        }
    }

    private Map<String, String> baseHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put(Constants.CONST_HOST, "ap-guangzhou.cls.tencentcs.com");
        headers.put(Constants.CONST_CONTENT_TYPE, Constants.CONST_PROTO_BUF);
        return headers;
    }

    private Map<String, String> params() {
        Map<String, String> params = new HashMap<>();
        params.put(Constants.TOPIC_ID, "topic");
        return params;
    }
}
