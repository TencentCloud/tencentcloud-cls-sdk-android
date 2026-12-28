package com.tencentcloudapi.cls.android.exceptions;

public class ResponseErrorException extends Exception {
    private final int httpCode;
    private boolean clockSkewUpdated;

    public ResponseErrorException(String error, int httpCode) {
        this(error, httpCode, false);
    }

    public ResponseErrorException(String error, int httpCode, boolean clockSkewUpdated) {
        super(error);
        this.httpCode = httpCode;
        this.clockSkewUpdated = clockSkewUpdated;
    }

    public ResponseErrorException(Throwable throwable, int httpCode) {
        super(throwable);
        this.httpCode = httpCode;
    }

    public int getHttpCode() {
        return this.httpCode;
    }

    /** 为兼容保留方法名：相对本次签名的偏移明显，即使由其它并发请求先完成校时也返回 true。 */
    public boolean isClockSkewUpdated() {
        return clockSkewUpdated;
    }
}

