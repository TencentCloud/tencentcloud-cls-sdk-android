package com.tencentcloudapi.cls.android.producer.util;

import com.tencentcloudapi.cls.android.producer.common.Constants;
import com.tencentcloudapi.cls.android.producer.common.ErrorCodes;

import java.io.UnsupportedEncodingException;
import java.math.BigInteger;
import java.util.Map;

/**
 * 鉴权模式判定与请求头组装。
 * <p>
 * 规则与 Go SDK 保持一致：
 * <ul>
 *     <li>secretId + secretKey 齐全：强鉴权（云 API 签名），uin 被忽略</li>
 *     <li>secretId / secretKey 不齐全且填写了 uin：弱鉴权（免密），仅携带 x-cls-auth-mode / X-CLS-Uin</li>
 * </ul>
 * 弱鉴权要求目标主题开启「匿名上传」中的「API/SDK 上传日志」，否则服务端返回 401。
 */
public final class AuthUtils {

    public enum AuthMode {
        /** 云 API 签名 */
        STRONG,
        /** 弱鉴权（免密），仅凭 uin */
        WEAK,
        /** 未配置任何凭证 */
        NONE
    }

    private static final BigInteger MAX_UINT64 = new BigInteger("18446744073709551615");

    private AuthUtils() {
    }

    public static boolean isStrongAuth(String secretId, String secretKey) {
        return !isEmpty(secretId) && !isEmpty(secretKey);
    }

    public static AuthMode resolveAuthMode(String secretId, String secretKey, String uin) {
        if (isStrongAuth(secretId, secretKey)) {
            return AuthMode.STRONG;
        }
        if (!isEmpty(uin)) {
            return AuthMode.WEAK;
        }
        return AuthMode.NONE;
    }

    /**
     * uin 必须是纯数字字符串，且在无符号 64 位整数范围内（与 Go 的 strconv.ParseUint 一致）。
     */
    public static boolean isValidUin(String uin) {
        if (isEmpty(uin) || uin.length() > 20) {
            return false;
        }
        for (int i = 0; i < uin.length(); i++) {
            char c = uin.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return new BigInteger(uin).compareTo(MAX_UINT64) <= 0;
    }

    public static String requireValidUin(String uin) {
        if (!isValidUin(uin)) {
            throw new IllegalArgumentException(ErrorCodes.INVALID_UIN + ": uin must be a digits-only uint64");
        }
        return uin;
    }

    /** 鉴权模式与本次请求实际用于签名的时钟偏移。 */
    public static final class RequestAuth {
        private final AuthMode mode;
        private final long signedOffsetMs;

        private RequestAuth(AuthMode mode, long signedOffsetMs) {
            this.mode = mode;
            this.signedOffsetMs = signedOffsetMs;
        }

        public AuthMode getMode() {
            return mode;
        }

        /** 仅用于 401 响应：弱鉴权不校时，强鉴权按本次签名时钟判断是否应重签。 */
        public boolean shouldRetryUnauthorized(double serverTimeSec) {
            return mode == AuthMode.STRONG && QcloudClsSignature.calibrateForRequest(serverTimeSec, signedOffsetMs);
        }
    }

    /**
     * 按鉴权模式向 headers 写入鉴权相关请求头。必须在写入其它 x- 前缀头之前调用，以保持签名覆盖范围不变。
     *
     * @return 实际采用的鉴权模式
     */
    public static AuthMode applyAuthHeaders(String method, String path, Map<String, String> urlParams,
                                            Map<String, String> headers, String secretId, String secretKey,
                                            String token, String uin, long expireMillisecond)
            throws UnsupportedEncodingException {
        return applyRequestAuth(method, path, urlParams, headers, secretId, secretKey, token, uin, expireMillisecond).getMode();
    }

    public static RequestAuth applyRequestAuth(String method, String path, Map<String, String> urlParams,
                                               Map<String, String> headers, String secretId, String secretKey,
                                               String token, String uin, long expireMillisecond)
            throws UnsupportedEncodingException {
        AuthMode mode = resolveAuthMode(secretId, secretKey, uin);
        long signedOffsetMs = QcloudClsSignature.getServerTimeOffsetMs();
        switch (mode) {
            case STRONG:
                String signature = QcloudClsSignature.buildSignature(secretId, secretKey, method, path,
                        urlParams, headers, expireMillisecond, signedOffsetMs);
                headers.put(Constants.CONST_AUTHORIZATION, signature);
                if (!isEmpty(token)) {
                    headers.put(Constants.CONST_X_CLS_TOKEN, token);
                }
                break;
            case WEAK:
                // 弱鉴权（免密）：只带明文身份头，不计算签名、不带 Authorization/Token
                headers.put(Constants.CONST_X_CLS_UIN, requireValidUin(uin));
                headers.put(Constants.CONST_X_CLS_AUTH_MODE, Constants.AUTH_MODE_WEAK);
                break;
            default:
                break;
        }
        return new RequestAuth(mode, signedOffsetMs);
    }

    private static boolean isEmpty(String s) {
        return s == null || s.isEmpty();
    }
}
