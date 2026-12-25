package com.tencentcloudapi.cls.android.exceptions;

public class ResponseErrorException extends Exception {
    private int httpCode;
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

    public boolean isClockSkewUpdated() {
        return clockSkewUpdated;
    }
}

