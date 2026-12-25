package com.tencentcloudapi.cls.android.producer;

import com.tencentcloudapi.cls.android.producer.util.AuthUtils;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class EventMessagesStatusCodeTest {

    @Test
    public void transientErrorsKeepEvents() {
        assertFalse(EventMessages.isDeleteEventsByCode(403));
        assertFalse(EventMessages.isDeleteEventsByCode(408));
        assertFalse(EventMessages.isDeleteEventsByCode(429));
        assertFalse(EventMessages.isDeleteEventsByCode(500));
    }

    @Test
    public void clientErrorsIncluding401DeleteEvents() {
        assertTrue(EventMessages.isDeleteEventsByCode(400));
        assertTrue(EventMessages.isDeleteEventsByCode(401));
        assertTrue(EventMessages.isDeleteEventsByCode(404));
    }

    @Test
    public void onlySignificantClockSkewOnStrongAuthIsKept() {
        assertTrue(EventMessages.isClockSkew(401, true, AuthUtils.AuthMode.STRONG));
        // 偏移未显著变化：密钥错误等，删除
        assertFalse(EventMessages.isClockSkew(401, false, AuthUtils.AuthMode.STRONG));
        // 弱鉴权不签名，401 只表示主题未开启匿名上传，删除
        assertFalse(EventMessages.isClockSkew(401, true, AuthUtils.AuthMode.WEAK));
        assertFalse(EventMessages.isClockSkew(401, true, AuthUtils.AuthMode.NONE));
        assertFalse(EventMessages.isClockSkew(403, true, AuthUtils.AuthMode.STRONG));
    }
}
