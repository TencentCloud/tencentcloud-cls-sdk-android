package com.tencentcloudapi.cls.android.producer.util;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.TreeMap;


/**
 * @author farmerx
 */
public class QcloudClsSignature {
    public static final String LINE_SEPARATOR = "\n";
    public static final String Q_SIGN_ALGORITHM_KEY = "q-sign-algorithm";
    public static final String Q_SIGN_ALGORITHM_VALUE = "sha1";
    public static final String Q_AK = "q-ak";
    public static final String Q_SIGN_TIME = "q-sign-time";
    public static final String Q_KEY_TIME = "q-key-time";
    public static final String Q_HEADER_LIST = "q-header-list";
    public static final String Q_URL_PARAM_LIST = "q-url-param-list";
    public static final String Q_SIGNATURE = "q-signature";
    public static final String DEFAULT_ENCODING = "UTF-8";

    private static Map<String, String> buildSignHeaders(Map<String, String> originHeaders) {
        Map<String, String> signHeaders = new HashMap<>();
        for (Entry<String, String> headerEntry : originHeaders.entrySet()) {
            String key = headerEntry.getKey();
            if (key.equalsIgnoreCase("content-type") || key.equalsIgnoreCase("content-md5")
                    || key.equalsIgnoreCase("host") || key.startsWith("x") || key.startsWith("X")) {
                String lowerKey = key.toLowerCase();
                String value = headerEntry.getValue();
                signHeaders.put(lowerKey, value);
            }
        }

        return signHeaders;
    }

    private static String buildSignMemberStr(Map<String, String> signHeaders) {
        StringBuilder strBuilder = new StringBuilder();
        boolean seenOne = false;
        for (String key : signHeaders.keySet()) {
            if (!seenOne) {
                seenOne = true;
            } else {
                strBuilder.append(";");
            }
            strBuilder.append(key.toLowerCase());
        }
        return strBuilder.toString();
    }

    private static String formatMapToStr(Map<String, String> kVMap) throws UnsupportedEncodingException {
        StringBuilder strBuilder = new StringBuilder();
        boolean seeOne = false;
        for (Entry<String, String> entry : kVMap.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            String lowerKey = key.toLowerCase();
            String encodeKey = URLEncoder.encode(lowerKey, DEFAULT_ENCODING).replace("+", "%20").replace("*", "%2A")
                    .replace("%7E", "~");
            String encodedValue = "";
            if (value != null) {
                encodedValue = URLEncoder.encode(value, DEFAULT_ENCODING).replace("+", "%20").replace("*", "%2A")
                        .replace("%7E", "~");
            }
            if (!seeOne) {
                seeOne = true;
            } else {
                strBuilder.append("&");
            }
            strBuilder.append(encodeKey).append("=").append(encodedValue);
        }
        return strBuilder.toString();
    }

    private static final long MIN_SIGNIFICANT_OFFSET_CHANGE_MS = 30_000L;
    private static volatile long serverTimeOffsetMs = 0L;

    /**
     * 使用服务端返回的时间更新签名时钟偏移；仅当偏移变化超过 30 秒时更新并返回 true。
     *
     * @param serverTimeSec 服务端时间（Unix 秒，可带小数），来自 401 响应的 x-cls-server-time
     * @return true 表示偏移已更新，需要保留日志并重新签名重试
     */
    public static synchronized boolean updateServerTimeOffset(double serverTimeSec) {
        return calibrateForRequest(serverTimeSec, serverTimeOffsetMs);
    }

    // 判断的是本次签名的时钟，而不是其它在途请求可能已经更新的全局时钟。
    static synchronized boolean calibrateForRequest(double serverTimeSec, long signedOffsetMs) {
        if (!(serverTimeSec > 0 && serverTimeSec < Long.MAX_VALUE / 1000.0)) {
            return false;
        }
        long candidateOffsetMs = (long) (serverTimeSec * 1000.0) - System.currentTimeMillis();
        if (Math.abs(candidateOffsetMs - signedOffsetMs) <= MIN_SIGNIFICANT_OFFSET_CHANGE_MS) {
            return false;
        }
        if (Math.abs(candidateOffsetMs - serverTimeOffsetMs) > MIN_SIGNIFICANT_OFFSET_CHANGE_MS) {
            serverTimeOffsetMs = candidateOffsetMs;
        }
        return true;
    }

    public static long getServerTimeOffsetMs() {
        return serverTimeOffsetMs;
    }

    public static void resetServerTimeOffset() {
        serverTimeOffsetMs = 0L;
    }

    /**
     * 当前签名时间窗口（秒），使用校准后的时钟计算。
     */
    public static long[] getSignWindowSeconds(long expireMillisecond) {
        return getSignWindowSeconds(expireMillisecond, serverTimeOffsetMs);
    }

    private static long[] getSignWindowSeconds(long expireMillisecond, long signedOffsetMs) {
        long nowMs = System.currentTimeMillis() + signedOffsetMs;
        return new long[]{nowMs / 1000 - 60, (nowMs + expireMillisecond) / 1000};
    }

    public static String buildSignature(String secretId, String secretKey, String method, String path,
                                        Map<String, String> paramMap, Map<String, String> headerMap, long expireMillsecond)
            throws UnsupportedEncodingException {
        return buildSignature(secretId, secretKey, method, path, paramMap, headerMap, expireMillsecond, serverTimeOffsetMs);
    }

    static String buildSignature(String secretId, String secretKey, String method, String path,
                                 Map<String, String> paramMap, Map<String, String> headerMap, long expireMillsecond,
                                 long signedOffsetMs) throws UnsupportedEncodingException {

        Map<String, String> signHeaders = buildSignHeaders(headerMap);
        TreeMap<String, String> sortedSignHeaders = new TreeMap<>();
        TreeMap<String, String> sortedParams = new TreeMap<>();

        sortedSignHeaders.putAll(signHeaders);
        sortedParams.putAll(paramMap);

        String qHeaderListStr = buildSignMemberStr(sortedSignHeaders);
        String qUrlParamListStr = buildSignMemberStr(sortedParams);
        long[] window = getSignWindowSeconds(expireMillsecond, signedOffsetMs);
        String qSignTimeStr = window[0] + ";" + window[1];
        String qKeyTimeStr = qSignTimeStr;
        String signKey = DigestUtils.hamcSha1(qKeyTimeStr.getBytes(), secretKey.getBytes());
        String formatMethod = method.toLowerCase();
        String formatParameters = formatMapToStr(sortedParams);
        String formatHeaders = formatMapToStr(sortedSignHeaders);

        String formatStr = formatMethod + LINE_SEPARATOR +
                path + LINE_SEPARATOR + formatParameters +
                LINE_SEPARATOR + formatHeaders + LINE_SEPARATOR;
        //System.out.println(formatStr + "\n");
        String hashFormatStr = DigestUtils.sha1(formatStr);
        String stringToSign = Q_SIGN_ALGORITHM_VALUE +
                LINE_SEPARATOR + qSignTimeStr + LINE_SEPARATOR +
                hashFormatStr + LINE_SEPARATOR;
        //System.out.println(stringToSign + "\n");
        String signature = DigestUtils.hamcSha1(stringToSign.getBytes(), signKey.getBytes());

        return Q_SIGN_ALGORITHM_KEY + "=" +
                Q_SIGN_ALGORITHM_VALUE + "&" + Q_AK + "=" +
                secretId + "&" + Q_SIGN_TIME + "=" +
                qSignTimeStr + "&" + Q_KEY_TIME + "=" + qKeyTimeStr +
                "&" + Q_HEADER_LIST + "=" + qHeaderListStr + "&" +
                Q_URL_PARAM_LIST + "=" + qUrlParamListStr + "&" +
                Q_SIGNATURE + "=" + signature;
    }



}