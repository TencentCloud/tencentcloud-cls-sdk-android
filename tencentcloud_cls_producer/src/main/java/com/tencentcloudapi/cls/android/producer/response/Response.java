package com.tencentcloudapi.cls.android.producer.response;

import com.tencentcloudapi.cls.android.producer.common.Constants;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The base response class of all sls response
 * 
 * @author farmerx
 * 
 */
public class Response implements Serializable {
	private static final long serialVersionUID = 7331835262124313824L;
	private Map<String, List<String>> mHeaders = new HashMap<>();
	private Integer httpStatusCode = 0;

	/**
	 * Construct the base response body with http headers
	 * 
	 * @param headers  http headers
	 *
	 */
	public Response(Map<String, List<String>> headers) {
		SetAllHeaders(headers);
	}

	/**
	 * Get the request id of the response
	 * 
	 * @return request id
	 */
	public String GetRequestId() {
		List<String> header = GetHeader(Constants.CONST_X_SLS_REQUESTID);
		return header.isEmpty() ? "" : header.get(0);
	}

	/**
	 * 获取服务端返回的 x-cls-server-time（Unix 秒），用于 401 时校准签名时钟
	 *
	 * @return 服务端时间（秒），不存在或非法时返回 0
	 */
	public double GetServerTime() {
		List<String> header = GetHeader(Constants.CONST_X_SLS_SERVER_TIME);
		if (header.isEmpty() || header.get(0) == null) {
			return 0;
		}
		try {
			double seconds = Double.parseDouble(header.get(0));
			return seconds > 0 && !Double.isInfinite(seconds) ? seconds : 0;
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	/**
	 * Get the value of a key in the http response header, if the key is not
	 * found, it will return empty
	 * 
	 * @param key key name
	 *
	 * @return the value of the key
	 */
	public List<String> GetHeader(String key) {
		List<String> header = mHeaders.get(key);
		if (header != null) {
			return header;
		}
		for (Map.Entry<String, List<String>> entry : mHeaders.entrySet()) {
			if (key != null && key.equalsIgnoreCase(entry.getKey()) && entry.getValue() != null) {
				return entry.getValue();
			}
		}
		return new ArrayList<>();
	}

	/**
	 *  设置http状态码
	 * @param code http code
	 */
	public void SetHttpStatusCode(Integer code) {
		this.httpStatusCode = code;
	}

	/**
	 *  获取http返回的状态吗
	 * @return Integer
	 */
	public Integer GetHttpStatusCode() {
		return this.httpStatusCode;
	}

	/**
	 * Set http headers
	 *
	 * @param headers http headers
	 *
	 */
	private void SetAllHeaders(Map<String, List<String>> headers) {
		mHeaders = new HashMap<>(headers);
	}

	/**
	 * Get all http headers
	 * 
	 * @return http headers
	 */
	public Map<String, List<String>> GetAllHeaders() {
		return mHeaders;
	}

}
