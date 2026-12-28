package com.tencentcloudapi.cls;

import android.system.Os;
import android.system.OsConstants;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

/** Validated destination for a single, manually initiated probe on this device. */
final class ProbeTarget {
    static final int HTTP = 0;
    static final int TCP = 4;
    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?");
    private static final Pattern NUMERIC = Pattern.compile("[0-9.]+");
    private static final Pattern PORT = Pattern.compile("[0-9]{1,5}");

    final String address;
    final int port;

    private ProbeTarget(String address, int port) {
        this.address = address;
        this.port = port;
    }

    static final class InvalidInput extends IllegalArgumentException {
        final boolean port;

        InvalidInput(boolean port) {
            super(port ? "Invalid TCP port" : "Invalid probe address");
            this.port = port;
        }
    }

    static ProbeTarget parse(int selection, String target, String tcpPort) {
        if (selection < HTTP || selection > TCP || target == null || target.length() > 2048) {
            throw new InvalidInput(false);
        }
        for (int i = 0; i < target.length(); i++) {
            if (Character.isISOControl(target.charAt(i))) throw new InvalidInput(false);
        }
        String address = target.trim();
        if (selection == HTTP) {
            validateUrl(address);
        } else {
            address = host(address);
        }
        int port = 0;
        if (selection == TCP) {
            if (tcpPort == null || !PORT.matcher(tcpPort).matches()) throw new InvalidInput(true);
            port = Integer.parseInt(tcpPort);
            if (port < 1 || port > 65535) throw new InvalidInput(true);
        }
        return new ProbeTarget(address, port);
    }

    private static void validateUrl(String address) {
        try {
            URI url = new URI(address);
            boolean https = "https".equalsIgnoreCase(url.getScheme());
            if ((!https && !"http".equalsIgnoreCase(url.getScheme())) || url.getHost() == null
                    || url.getRawUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null
                    || url.getRawAuthority().endsWith(":")
                    || (url.getPort() != -1 && url.getPort() != (https ? 443 : 80))) {
                throw new InvalidInput(false);
            }
            host(url.getHost());
        } catch (URISyntaxException e) {
            throw new InvalidInput(false);
        }
    }

    private static String host(String address) {
        if (address.indexOf(':') >= 0) {
            String literal = address;
            if (literal.startsWith("[") && literal.endsWith("]")) literal = literal.substring(1, literal.length() - 1);
            InetAddress ip = Os.inet_pton(OsConstants.AF_INET6, literal);
            if (ip == null) throw new InvalidInput(false);
            // A trailing double colon can be misread as a port separator by the SDK's host normalizer.
            return literal.endsWith("::") ? ip.getHostAddress() : literal;
        }
        String name = address.endsWith(".") ? address.substring(0, address.length() - 1) : address;
        if (name.isEmpty() || name.length() > 253) throw new InvalidInput(false);
        if (NUMERIC.matcher(name).matches()) {
            if (Os.inet_pton(OsConstants.AF_INET, address) == null) throw new InvalidInput(false);
        } else {
            for (String label : name.split("\\.", -1)) {
                if (!LABEL.matcher(label).matches()) throw new InvalidInput(false);
            }
        }
        return address;
    }
}
